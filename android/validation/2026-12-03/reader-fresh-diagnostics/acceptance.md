# Reader failure diagnostics and complete-suite replay — 2026-12-03

This is diagnostic evidence, not a reader fix or milestone release.
The production APKs are byte-identical to the preference-actions pair. The test
APK includes the latest notification-readiness tests and a failure-only
cached/fresh reader-tree comparison. No normal navigation, predicate, timeout,
production reader, persistence or model pipeline is changed by this diagnostic.

- API31 / FullOcr / emulator-5556: **500 passed,65 conditional skips,0 failures**,
  565 terminal cases,426.213 seconds.
- API34 / Standard / emulator-5554: **499 passed,65 conditional skips,1 failure**,
  565 terminal cases,468.917 seconds.
- Both app/test pairs built; both strict lint tasks succeeded. Installed APK
  hashes were independently read back and matched the frozen copies.

The prior TXT initial-middle-page timeout did not reproduce. Its original
failure remains in `preference-actions/full-api34.log`; the new failure-only
snapshot did not run and provides no causal evidence about that original fault.
The earlier API31 library-navigation timeout also remains an unresolved historical
failure rather than a demonstrated fix.

The new API34 failure is
`QueryBackDeviceTest.phoneCrossChapterSourceRestoresDraftScrollAndExactEpubCfiWithoutModel`,
waiting for `initial reader anchor` after finding the fixture text. That predicate
reads the actual persisted chapter/CFI, not accessibility nodes. A stale node
cache cannot explain this assertion by itself. The independently retained failure
screenshot shows the synthetic third chapter at paragraph zero/page1, although
the fixture requested character2400. This establishes an incorrect initial
visible location in this execution; it does not yet identify which lifecycle or
save path replaced the expected position. The preceding text-presence check
can match a node exposing the full chapter and does not prove that character2400
is visible. Debugging continues; the full reader regression release gate stays
**OPEN**.

`syntheticReaderUiState` is now bounded to192 nodes,depth16 and a best-effort750ms
per cached/fresh snapshot, with six numeric page descriptions at most. It only
runs after the original assertion has failed. On API34 the fresh snapshot clears
the platform cache; all visited nodes are refreshed on both APIs. Only generated
fixture identity flags, numeric geometry/page/chapter, known UI flags and
exception class names are emitted. Individual Binder operations do not have a
hard750ms timeout. The original failure is always rethrown, never turned into a
pass by the fresh snapshot.

Raw runner outputs, exact case identities, build/lint log, provenance and
installed hash reports are retained here. The screenshot contains only the
synthetic fixture and app controls. No private source-book text or model
credentials are included. Core source hashes were checked against the unchanged
8cce943a Git blobs; the diagnostic APK source inventory predates the separate
in-progress global-preference-delta implementation.
