# M6 atomic preference state and portable database transport — 2026-12-03

This increment implements the versioned register/projection binding and whole-database portable transport. It does **not** complete M6 or enable native preference collection, authorized decision/reset/undo writers, global incremental sync, gateway adoption or UI. The complete offline regression has one unresolved API 31 reader startup failure; its release gate remains open.

## Behavior

- Existing v22 `tb_reader_profile_items.value_json` holds the complete bounded state envelope, observed revision ceiling and optional local candidate. All derived SQLite columns must agree with that envelope. Reset has an inert candidate-status projection and cannot be mistaken for a suggestion or confirmed preference.
- Export validates every known envelope/projection before discarding candidates, reconstructs evidence-free committed/reset rows, removes candidate-only rows, and erases freed bytes through the existing secure-delete/VACUUM staging boundary. Unknown state versions/privacy layouts fail without modifying the source. Arbitrary unrelated legacy values, including historical non-JSON text and duplicate-name opaque JSON, retain their bytes and prior behavior.
- Staged restore validates local and incoming rows, merges complete registers, retains the maximum observed counter even when its operation loses, and never fabricates witnesses or upgrades legacy values into registered decisions. Registered resets take precedence over future-dated legacy decisions. Existing legacy-vs-legacy conflict and rejection expiry rules remain intact.
- Legacy reset markers map to evidence-free reset revisions using their positive clock and a reserved `legacy.` device ID derived from SHA-256 of the exact UTF-8 marker device. A registered decision must acknowledge the observed reset. Tombstones remain portable. Reset, decision and undo proposals use the durable counter ceiling without changing the original effective decision/expiry times.
- The pure context helper returns deterministic fixed hints and adopted keys only for unambiguous, supported, confirmed closed-vocabulary decisions. It has no gateway caller, request or mutation authority.

No database schema, settings backup version, dependencies, provider pipeline or production reading interaction was changed. Snapshot/restore use the existing library mutation gate through their existing caller; future writers must acquire it.

## Fresh verification

| Check | Result |
| --- | --- |
| Shared core JVM | 393 passed, zero skipped/failures/errors; includes 14 new context/counter tests |
| Standard JVM | 303 passed, one conditional skip, zero failures/errors |
| FullOcr JVM | 303 passed, one conditional skip, zero failures/errors |
| New state/transport targets plus raw register bridge | API 31 FullOcr: 59/59; API 34 Standard: 59/59; zero skips/failures |
| Complete default Android suite, frozen pair | API 31 FullOcr: 477 passed / 64 conditional skips / **one failure**, 456.890 s |
| Complete default Android suite, frozen pair | API 34 Standard: 478 passed / 64 conditional skips / zero failures, 472.026 s |
| Both app/test APKs | Built successfully |
| Both strict lint reports | Zero errors and zero MissingTranslation; no exemptions added |
| Kotlin/Native iOS simulator framework | `linkDebugFrameworkIosSimulatorArm64` passed, 33 s; no runtime tests in this increment |
| Independent review | Final scoped state/classifier/reset review reported no concrete remaining finding; no independent test execution |

The 59-case set contains 44 new Android state/snapshot/import/reset tests and the 15 existing raw register bridge tests. File-backed SQLite tests verify source bytes and staging cleanup, witness-byte removal, malformed/opaque privacy refusal, conflicting revisions, every derived field, missing tables, legacy compatibility and reset acknowledgement. Default-suite opt-in and unavailable-platform skips are listed individually in `results.json`; they are not passes or replacements for real model, physical TTS, WebDAV or specialized UI acceptance.

The API 31 full-suite failure is `NativeReaderLifecycleTest.epubBackwardBodyEdgeTapOpensPreviousChapterLastPageAndRestoresCfi`, at `openLibraryBook`: `Timed out waiting for library search ready after splash`. The preceding TXT background restore passed; the same EPUB test passed on API 34. No causal attribution or production fix is claimed. Follow-up diagnostics/reproduction are separate from this frozen pair; a later passing retry cannot erase this failure.

Initial failures are retained: the first compile exposed an internal shared utility that needed a documented public bounded snapshot API. The initial 38-case device targets each had two new assertions requiring IllegalArgumentException while Android correctly rejected malformed input with MalformedJsonException; final assertions accept only those two validation error types. Review also identified a witness JSON suffix injection, fixed with exact wrapper-key validation and new regression cases. Validation behavior and timeouts were not loosened.

## Reproduction and provenance

From `android/`, with Java 17:

```sh
./gradlew :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest \
  :app:assembleStandardDebug :app:assembleFullOcrDebug \
  :app:assembleStandardDebugAndroidTest :app:assembleFullOcrDebugAndroidTest \
  :app:lintStandardDebug :app:lintFullOcrDebug
./gradlew -PenableIos=true :core:linkDebugFrameworkIosSimulatorArm64
```

Each device was explicitly selected with `adb -s`. Standard was installed on `emulator-5554` / API 34 and FullOcr on `emulator-5556` / API 31. Full invocation:

```sh
adb -s DEVICE shell am instrument -w -r \
  com.aceinandroid.inkflow.test/androidx.test.runner.AndroidJUnitRunner
```

Frozen app/test APKs and SHA256SUMS: `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-state/`.

- Standard app: `abc1acbd7318de3945c1affb4b88014419d216dfec6e5bb7cdf615dde2259104`.
- FullOcr app: `39ce53d87dbf7e08fc1074b19e5ebd774feff50e93dafa4493c688b1aa013df0`.

`provenance.json` records the base commit, final post-build source inventory and all four APK hashes; this is not a signed compiler-input attestation. Initial failed-test APKs were not frozen; their logs are retained and must not be attributed to the final hashes. The separate Pixel8 two-hour reader run still uses the earlier c5743a49 mystery-reader pair; it was not interrupted, updated or counted as this batch's acceptance. Its final result is recorded separately when available.
