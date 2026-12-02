# Global preference delta and initial reader anchor — 2026-12-03

This batch implements the global native preference incremental transport and fixes a
source-reachable initial chapter-load race. It does not complete M6 or release the
whole Android regression gate. One fresh API31 initial-body test fails and is retained.

## Implemented behavior

- The existing WebDAV runner executes `inkflow.reader-preferences.v1` once outside
  the book loop, also for an empty library. The directory is
  `inkflow/data/reader-preferences/v1`; the envelope contains no book key or language.
- The adapter projects only supported registers and profile reset fences from v22
  tables. Candidate observations/session witnesses and action journal snapshots
  remain local. Capture and whole-package merge hold the shared library lock before
  resolving the current database, then transact. Merge preserves losing counters,
  original rejection expiry and compatible local candidates. Imported extra UNIQUE
  constraints cannot replace another row: writes use explicit CONFLICT_ABORT.
- Unsupported privacy layouts fail closed without altering local bytes. Plain legacy
  rows are not silently assigned revisions; outbound skips them, and an incoming
  operation targeting an existing legacy row rejects its whole package. Receiving
  sync neither creates a decision journal entry nor grants model authority.
- ReaderScreen freezes keyed load inputs at composition time and validates the load
  after suspension and before consuming pending targets/publishing content. The prior
  effect could register with a null document and later observe its updated delegate,
  consume the resume offset, and reload at zero. This is a demonstrated reachable
  source defect; the exact scheduling of the historical failure is not proven.
  Previously queued position writes are not withdrawn by this fix.

## Frozen build and provenance

Base commit: `3d6f2dfe58edb15b4addea9ef82ace906a444d9a`, plus the exact dirty source
snapshot in [provenance-attempt1.json](provenance-attempt1.json). All **626** recorded
app/core source and test files were rehashed after the runs, with zero differences.
Four frozen APKs are in
`/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/preference-delta-reader-load-attempt1/`.
Installed app/test hashes and platform fingerprints were independently read back:
[API31](installed-api31.json), [API34](installed-api34.json).

| Artifact | SHA-256 |
| --- | --- |
| Standard app | `3c4ea46d7fa52178a69e618a3f5e7b42ab6c8da5625f8c30e80b400167009676` |
| FullOcr app | `a9a6ce6e3d319930d2cdc91cdca01984b879dbc14d5c190e72f532440e2470e6` |
| Standard test | `d052430a798ca1ef0fbbd25f6def56fd91f75fcc9924fb369a65426c6ee15c68` |
| FullOcr test | `5efbfb9bea6b24806af445ce01bdfc20720b985164c049662b6a9203172fb8ad` |

`build3.log` is the final build: core JVM tests, both flavor JVM tests, both app and
test APKs, strict lint, BUILD SUCCESSFUL (33s). `build1.log` predates the final
source. `build2.log` preserves an intermediate compile failure while the new test
source was incomplete; it is superseded by build3, not omitted from the evidence.

## Fresh validation

| Check | Passed | Conditional skips | Failed | Duration |
| --- | ---: | ---: | ---: | ---: |
| Core JVM | 393 | 0 | 0 | see build3 |
| Standard JVM | 303 | 1 | 0 | see build3 |
| FullOcr JVM | 303 | 1 | 0 | see build3 |
| API31 FullOcr focused sync | 43 | 0 | 0 | 1.816s |
| API34 Standard focused sync | 43 | 0 | 0 | 5.596s |
| API31 FullOcr focused reader | 10 | 1 | 0 | 96.808s |
| API34 Standard focused reader | 10 | 1 | 0 | 115.556s |
| API31 FullOcr complete default | 531 | 65 | **1** | 448.078s |
| API34 Standard complete default | 532 | 65 | 0 | 462.808s |

Each complete suite has 597 terminal cases; diagnostic stream events are not counted
as test cases. Focused sync includes23 real SQLite store cases,8 package,8 branch
and4 runner cases. Focused reader covers lifecycle, hardware keys and QueryBack,
including the previously failing exact initial EPUB anchor. Conditional/opt-in
skips are not passes or validation of their external environments.
Both strict lint tasks have zero errors and zero MissingTranslation, and each
reports136 warnings. No translation exemption was added. Exact case results:
[build](build-results.json), [focused](target-results.json), [complete](full-results.json).
Raw instrumentation output remains in `sync-api*.log`, `reader-api*.log`
and `full-api*.log`; all devices use explicit serials.

## Fresh failure and unresolved historical evidence

API31 fails
`ReaderVolumeKeysTest.volumeDownMovesFromChapterToVisibleText` at line108,
waiting for the initial chapter/body, **before any page key is dispatched**.
Its original budget of100 polls with100ms sleeps, plus lookup execution time, and
original assertion remain unchanged. This is not a measured10s wall-clock deadline. The failure snapshot
shows the synthetic first chapter and `First.`. The cached tree read after the
failure screenshot still contains a ProgressBar; the next tree read contains
`First.` and `Chapter 1, 1/1`. On API31 this helper does not clear the accessibility
cache between those two reads. The sequence supports investigating a stale tree,
but it does not exclude actual loading completion after the deadline and cannot
prove a cache-only cause. The test failed; the report does not turn this into a pass.

![Synthetic failure screenshot](api31-initial-txt-failure.png)

Raw snapshot trees remain in the frozen artifact directory under `volume-failure`.
The final exception's visible label summary already includes the target body.
No assertion/timeout was relaxed and no automatic retry masks the failure.

Earlier API31 library-navigation, API34 TXT page and API34 EPUB initial-anchor
failures remain in [the prior diagnostic report](../reader-fresh-diagnostics/acceptance.md)
and [preference-actions](../preference-actions/acceptance.md). The EPUB predicate
passes in this batch; that does not establish all historical triggers or close
other failures. The complete Android release gate remains open.

## Limitations and milestone gates

- No fresh physical multi-device WebDAV exchange was performed. These are actual
  Android SQLite/protocol/runner fixture tests, without a live server request.
- Native preference collection/Beta gating, production decision UI, gateway typed
  adoption/adopted-key audit remain pending; transport cannot enable those features.
- No private model request, live generation, latest-build two-hour reading run,
  before/after performance comparison, lockscreen/Bluetooth, E-INK/foldable or iOS
  parity acceptance was performed. Earlier true-device results belong to their
  own frozen build and are not inherited here.
- Unknown/legacy compatibility restrictions above are intentional observable limits.
  The existing per-branch sync transaction model can commit earlier branches before
  a later profile capture rejects the overall run.
- M0–M7 remains active. This is a reviewable implementation increment with one open
  fresh Android regression failure, not a milestone-completion declaration.
