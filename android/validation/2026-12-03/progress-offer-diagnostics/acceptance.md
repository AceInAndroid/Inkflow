# Progress-offer UI failure diagnostics — 2026-12-03

The earlier `2fdae562` default657 API31 run ended 577 pass /79 conditional skip /1 failure: after the first Library click, Search books did not appear to the test. The unchanged single replay passed. That history and its unknown cause remain in [the original report](../mystery-stable-reference/acceptance.md).

## Change

Only `NativeProgressOfferUiTest` is changed in Android. The test records its current semantic step and up to32 actions, with fixed aliases, clicked-node/ancestor visibility, clickability, window IDs and bounds. Failure reporting runs before the original cleanup and rethrows the same failure. Queries, polling counts/delays, cached node traversal, click fallback, assertions, navigation and database operations stay unchanged. No production Android feature was modified to make this test pass.

Failure-only snapshots inspect at most192 nodes, depth16, active root plus at most8 interactive windows, and at most24 recognized matches. The750ms deadline is cooperative between accessibility calls, not a hard Binder-call timeout. Truncation is disclosed. An unobserved label does not prove absence. No arbitrary UI text/descriptions, exception contents, private book data, full trees or screenshots are serialized. Diagnostic exceptions cannot replace the business failure. Action bookkeeping can affect execution timing; passing after this addition does not establish a root-cause fix.

## Fresh verification

- Both flavor test APK builds and strict lint succeeded (`build-attempt1.log`). Same Android production APKs as the M7 core increment. The shared facade adds immutable configured Skill preview/merge/export, Swift error boundaries, and an exact definition guard before gateway execution. Core417/417 and the device/simulator XCFramework build pass (`core-framework.log`, `core-results.json`); both flavor JVM suites303pass/1existing skip and both production APKs/lint pass (`jvm-apk-lint.log`, `jvm-lint-results.json`). iOS UI validation is separate and still in progress.
- Targeted API31 FullOcr:1/1 pass,10.096s; API34 Standard:1/1 pass,8.467s. No skip/failure. See `targeted-*.log/json`.
- Both default657 suites completed with **578 passed /79 conditional skips /0 failures**: API31 FullOcr668.717s, API34 Standard714.4s. See `full-*.log/json`. ADB exit0 or final instrumentation code alone is never treated as success. This establishes the current snapshot's default regression result; it does not explain or erase the earlier intermittent failure.
- Four installed APK SHA256 hashes match this build; `artifacts.json` and `installed-provenance.json`. Frozen source manifest: `source-sha256.json`.
- `summarize.py` parses complete terminal test events, separate skipped/failing cases, expected count and final runner output. Its results matched both historical attempt4 JSON case maps/counts/durations. Diagnostics status bundles without class/test never become test cases.

Independent read-only review found no concrete correctness/privacy issue. It checked behavior preservation, failure capture before cleanup, bounds and error isolation; no device/tests were run by the reviewer. No previous failure is deleted or reclassified.

## Boundaries

Only emulator-5556/API31/FullOcr and emulator-5554/API34/Standard were addressed. No physical device, user EPUB or private model was accessed. Conditional skips remain outside passed coverage. This is test diagnosis and current-build regression, not proof of the old intermittent failure's cause or all M0—M7 requirements. Current-build two-hour reading, physical E-INK/foldable, lock-screen/Bluetooth, live multi-device/WebDAV and full iOS feature parity retain their own gates.
