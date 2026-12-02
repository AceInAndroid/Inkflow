# Pixel8 system speech and media-control acceptance — 2026-12-03

**Real system speech callbacks passed, but the original notification-control failure remains unexplained.** This report does not claim lockscreen or physical Bluetooth acceptance.

Device: Pixel8/API37, Google system TTS service. Original frozen app/test pair c5743a49 is identified in `original-build.json`; final diagnostic pair is the combined preference-actions Standard build, exact hashes/source in `../preference-actions/provenance.json`.

| Invocation | Passed | Conditional skip | Failed | Seconds |
| --- | ---: | ---: | ---: | ---: |
| Original real engine callbacks | 3 | 0 | 0 | 3.113 |
| Original media/voice suite | 4 | 1 | **1** | 23.795 |
| Same-build single-case replay | 1 | 0 | 0 |0.553 |
| Same-build six-case replay | 5 | 1 | 0 |13.343 |
| New diagnostic pair, combined9 cases | 8 | 1 | 0 |See results.json |

The skipped case specifically requires **no installed TTS engine**; Pixel8 has one. The green cases exercise real natural completion/paragraph callbacks and source identity, stop/pause/resume, voice persistence, timer retention, notification controls and completion cleanup. They do not establish a reliable sentence-range callback, audible quality, listening across book/page navigation, lockscreen display or a physical headset command. The existing tests temporarily disable configured online synthesis and restore saved narration/online settings in finally; no credentials or narration source text are committed.

## Original failure and correction

The original frozen test failed at `NativeNarratorDeviceTest.kt:109`, waiting for **PAUSED after the first notification action**, before checking paused notification text or sending Resume. Earlier commentary called it a resume timeout; exact frozen line inspection corrects that description.

The startup service publishes a PREPARING notification with only Stop at index0; PLAYING publishes Pause at index0 and Stop at index1. The old test waits only for a matching title before indexing action0. This is a concrete test-readiness defect. Original system markers show initial PLAYING followed by BUFFERING/actions0 and immediate session destruction, consistent with Stop. **The actual selected PendingIntent was not recorded, so causal attribution to this specific failure remains a hypothesis.** Focus/engine failure is not proved.

The test now buffers a bounded48-event state/command trace and records whitelisted control labels from the exact snapshot it sends. On the original state wait failing, it adds phase/control flags before cleanup, without retrying commands, changing predicates/timeouts or converting later observations into success. Production narration code is unchanged. The final diagnostic run passed and emitted no failure trace; green replays alone do not close the original gate. The next test refinement must validate expected notification phase/control semantics rather than assuming action indices.

## Evidence and gaps

`tts-callbacks.log`, `tts-device.log` (original failure), `tts-controls-replay.log`, `tts-device-replay.log`, and `diagnostic-pair.log` preserve raw runner output. `results.json` uses terminal testcase identities and separates skips. `original-failure-system-extract.log` contains only the six whitelisted own-app focus/session markers, avoiding the private full device logcat.

No phone lock/unlock, identity-verification setting, unrelated app or user library operation was performed. Voice-engine callbacks and media PendingIntents cannot substitute for actual Bluetooth/lockscreen acceptance. The original failure remains open pending action-specific evidence or a justified readiness correction with its own validation.
