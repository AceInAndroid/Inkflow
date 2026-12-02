# M6 global authorized preference actions — 2026-12-03

## Delivered boundary

The native internal preference adapter now extends `NativeReadingActions` rather than creating another write/journal pipeline. Explicitly authorized confirm/reject/reset operations require an expectation captured over the complete current v22 row **and retained reset markers**. New decisions accept only the closed core vocabulary. Opaque/legacy/malformed states remain unchanged and cannot be silently upgraded or erased.

Global profile actions use the existing `tb_agent_actions` type `profile`, null `book_id`, and exactly bound scopes/metadata. History returns global records only; generic book undo refuses profile records. Both state and journal share the existing transaction and `NativeLibraryMutationGate`, which also protects backup/restore replacement. Ordinary book journal cleanup cannot mutate profile records outside that gate.

Undo requires explicit authorization, a fresh expectation, unchanged current state/projection/reset markers, the validated original snapshots and a lifetime strictly below30 days. It emits a higher register revision rather than restoring an old counter or deleting the state. Restoring a rejection preserves its original90-day expiry, even if already expired. Known reset fences are acknowledged; overflows fail without committing state or journal. Unknown journal layouts cannot restore arbitrary tables.

Portable snapshot sanitation continues to discard the entire local profile action record, both snapshots and metadata; candidate witnesses remain device-local. No table/schema/backup version, dependency, provider pipeline or automatic request was added.

**This is an internal backend API with no production UI/collection/gateway caller.** Native collection, Beta wiring, preference UI, global incremental delta and adopted-key request audit remain open. It is not M6 completion. Legacy rows intentionally require a future explicit migration/reset contract; this adapter fails closed.

## Fresh verification

| Check | Result |
| --- | --- |
| Core JVM | 393 passed, zero skips/failures |
| Standard JVM | 303 passed, 1 existing conditional skip |
| FullOcr JVM | 303 passed, 1 existing conditional skip |
| Standard/FullOcr app and test APKs | All four build |
| Strict lint per flavor | Zero errors and MissingTranslation, no exemptions added |
| API31 FullOcr related device target | **107/107**, zero skips/failures,6.204s |
| API34 Standard related device target | **107/107**, zero skips/failures,12.393s |
| Independent review | Read-only source/test review, no concrete findings; no independent execution |
| API31 FullOcr complete default suite | 500 passed/64 conditional skips/zero failures,436.909s |
| API34 Standard complete default suite | 499 passed/64 conditional skips/one TXT page-node timeout,444.706s |

The107-case target includes22 new real SQLite preference action cases plus existing coach, mystery, completed-book, reading-domain, note-organization, portable-import and reset regressions. It covers unauthorized/stale zero writes, global/book isolation, ninety-/thirty-day boundaries, hash/projection/reset conflicts, monotonic clocks/overflow, malformed/opaque inputs/journals, shared-gate contention, concurrent decisions, trigger-induced rollback, and physical removal of witness/snapshot/metadata bytes from staged exports while preserving the source and unrelated book journal.

Tests use isolated fixture databases, not the user's library. No model request is introduced by this boundary. Complete default regression, authentic session collection, global delta transport, UI and real multi-device restore remain distinct gates. The earlier API31 library-search timeout is retained in its original report; successful related targets do not explain it.

## Reproduction and artifacts

From `android/` with Java17:

```sh
./gradlew :core:jvmTest :app:testStandardDebugUnitTest :app:testFullOcrDebugUnitTest :app:assembleStandardDebug :app:assembleFullOcrDebug :app:assembleStandardDebugAndroidTest :app:assembleFullOcrDebugAndroidTest :app:lintStandardDebug :app:lintFullOcrDebug
```

Device target classes and terminal case identities are retained in `results.json`; raw commands/results are in `target-api31.log` and `target-api34.log`. `build-unit-lint.log`, `build-results.json`, and `provenance.json` retain build evidence and the frozen source/APK inventory. This inventory is not a signed compiler-input manifest.

Frozen APKs are in `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-actions/`. Standard app SHA256 `e7bc744a62a57c90a010c72e5af98878255d6e9ff670b8907d8cbf0046ae8f6e`; FullOcr app `90206a481b53418c6c790a600874e16679b013943b7e1abcbfd113805033929f`. This pair also contains failure-only narration test diagnostics; production narration code is unchanged. Physical TTS9-case execution is reported separately in `../tts-pixel8/` and does not inherit the earlier c5743a49 two-hour result.


## Full default-suite follow-up

Both runners completed564 terminal cases on the original preference-actions frozen pair (before the later TTS-readiness test refinement). **The full regression gate remains open.** API34 `backgroundingTxtAtMiddlePreservesProgressAndOffset` timed out waiting for the restored middle page during initial opening, before its actual background cycle. Activity was RESUMED, reading gate active, stored chapter1/offset11445/progress0.49999271911813964 correct; the cached accessibility summary had the fixture header but no page node. Neither actual rendering failure nor stale accessibility is proved. API31 passed the same case. This is a separate failure from the earlier API31 library-search timeout; both originals remain recorded.

`full-api31.log`, `full-api34.log`, terminal counts/skips in `results.json` and installed APK readback hashes in `installed-api31.json`/`installed-api34.json` preserve the evidence. Passing107 related action cases does not erase this reader failure. The profile adapter still has no production reading caller; no causality to the new preference API is asserted.
