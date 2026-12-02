# API31 reader navigation failure diagnostics — 2026-12-03

## Result and limit

The unchanged production FullOcr app plus failure-only test diagnostics passed the sequential TXT-background/EPUB-backward replay **2/2 in 56.362s**, then the complete default suite **478 passed / 64 conditional skips / 0 failures in 447.196s** (542 terminal cases). Diagnostic stream events are excluded from testcase counts. Exact skipped cases are retained in `results.json`.

This is non-reproduction, not a causal fix. The original frozen API31 suite failure in [preference-state/full-api31.log](../preference-state/full-api31.log) remains recorded and its regression release gate stays open. API34 initially passed 478/64/0; no fresh API34 diagnostic runtime execution is claimed.

## Change

`NativeReaderLifecycleTest.openLibraryBook` now attaches bounded, whitelisted cached/fresh accessibility flags and Activity lifecycle to its original assertion **only on failure**. Existing actions, predicates, navigation and wait durations are unchanged. A fresh-tree observation never retries or converts the original failure to a pass. The diagnostic traverses at most 192 nodes, depth16, 24 known-label matches, with a best-effort 750ms traversal budget per snapshot; individual platform binder calls are outside a hard deadline. Arbitrary UI/book text is excluded.

The original failure occurred before EPUB entry while waiting for library search after splash. A stale accessibility descendant is a hypothesis only; neither it nor navigation/splash timing is established as the cause. The successful replay/full retry produced no new failure snapshot.

## Build and provenance

Both flavor test APKs build and both strict lint tasks pass. The API31 app is the original preference-state FullOcr app; app SHA256 `39ce53d87dbf7e08fc1074b19e5ebd774feff50e93dafa4493c688b1aa013df0`, diagnostic test SHA256 `c066275f8876b3f0452af5fe291cac1ae21338e6bd3785bbdb1b61b3255d06d9`. Installed hashes were independently read back. See `provenance.json` and `installed-build.json`; the production base is 47bc1c7e. No production source changed in this batch.

## Evidence

- `two-tests-api31.log`, `full-api31.log`: raw runner output.
- `fullOcr-build-lint.log`, `standard-build-lint.log`: build/lint outcomes.
- `api31-failure-lifecycle-extract.log`, `failure-extract-provenance.json`: whitelisted original lifecycle interval; full local logcat not committed.
- `results.json`: terminal case counts, skipped identities and explicit remaining gate.

No new private model request, source EPUB content or credential is included.
