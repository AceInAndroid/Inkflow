# Inkflow implementation and validation — December 3, 2026

M0–M7 remains an active implementation goal. These are bounded results, not milestone completion. Previous integration/build/device evidence is in the [December 1 report](IMPLEMENTATION_2026-12-01.md).

## Real-book Anthropic recovery

The specified EPUB completed the explicitly resumed Anthropic whole-book task on the physical API 29 device: 63/63 checkpoints with integrity verified; 109 completed requests/transport attempts in this recovery attempt; 134 explicitly full-view materials and nine safe-view materials. The instrumentation test passed in 4,939.127 seconds and cleaned up its recovery fixture. The prior failures at 3/63 and 4/63 remain in the historical record. This proves recovery of a frozen authorized task; it does not establish first-attempt reliability, output quality, or accurate provider token accounting. Provider-reported inputTokens=109 is suspiciously small and is not an independently verified input count. [Safe report](validation/2026-12-03/book-generation/anthropic-resume-completed.json); [test log](validation/2026-12-03/book-generation/anthropic-resume-completed.log).

## Reader interaction regression

A new actual-touch test enables E-INK mode, long-presses a word, extends across two pages, retracts exactly to the original word, extends again, saves a highlight and reopens the database and reader. The API 34 standard test against baseline 87f53dba passed (1 test, 9.303 seconds). Exact quote/CFI are checked, along with zero AI HTTP calls, transport attempts and usage. The first test attempt failed because Android accessibility omitted canvas offsets; the revised test reads public Compose semantics as the existing harness does. This baseline result is distinct from validation of the pending M5 changes; physical E-INK and FullOcr remain unverified by that baseline run.

## M5 mystery lifecycle increment

ATLAS uses optional response-local IDs and explicit clue/event references to mysteries in the same response. Exact Evidence and the existing same-provider, one-correction rule remain mandatory. The action boundary maps references to stable artifact IDs and validates scopes, rather than inferring associations from names. Legacy arrays remain supported.

Reader decisions are separate versioned payload metadata: a narrative revelation never resolves a mystery automatically. Explicit confirmation resolves or reopens a read-visible mystery. The action revalidates the displayed material, actual persisted reading cursor and exact book quotation, preserves unknown payload fields, and rejects unknown decision/schema versions. Actions use the existing transaction/journal and 30-day conflict-safe undo. Undo writes a newer artifact timestamp so its restored state can supersede the already-synced abandoned state. Decision display is gated by both the captured progress and character position. The existing v22 table and ordinary artifact sync/ZIP path are reused.

Remaining M5 scope includes cross-response/cross-chapter generated associations and complete live-fiction quality acceptance. M6 native preference ingestion/context/UI and iOS/iPadOS parity remain open. Hardware narration/Bluetooth, physical E-INK/foldable, complete real WebDAV restore/multi-device acceptance, and other roadmap gates must not be counted as passed.

## Integrated validation and APKs

The final ID-mapping build passed shared core JVM **352/352**, and each Android flavor's JVM suite reported **303 passed, one opt-in skipped**, zero failures. Both app/test APK pairs built. Both strict lint XML reports contain zero errors and zero missing translations.

On API 31 FullOcr and API 34 Standard, **57/57** targeted instrumentation tests passed per device: 13 mystery action/codec/persistence/sync/ZIP contracts, 13 ATLAS parser/routing/correction tests, 16 existing generation tests, 14 completion regressions and the E-INK touch selection test. The four-language compact UI opt-in then passed **4/4** per device, at 360dp and 1.3 font scale. It exercises cancellation, explicit confirmation, reopen and the existing history undo buttons; exact saved position/source, unrelated artifacts and opaque payload remain unchanged, and the calibrated network canary/usage/session/task checks detect no model activity. [Safe counts](validation/2026-12-03/mystery/results.json) and per-device logs are retained alongside the earlier failed attempt.

The first integrated pass of the expanded 57-test set had one failure per device: a new guard incorrectly collapsed two distinct response-local mystery IDs with matching titles/quotes. The fix namespaces explicit response-local identities in the stable hash, preserves the legacy no-ID identity/dedup behavior, and checks persisted reference targets against their book/source/scope/schema before linking. The final 57-test runs passed. Earlier 53-test runs also passed before this added guard; they are not the final acceptance evidence.

APKs are installed on the test devices and copied outside Git to `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/mystery-reader/`, with `SHA256SUMS` and both test APKs:

- Standard app: `a056f4072bc99affcb2f9d34bf057ed25b52d934fe716d1915676908bea0628b`.
- FullOcr app: `bffa3b702700fcce51981ffce73d5357bf8eee014a92dcbb551321d576630072`.

The full default instrumentation suites are running separately; no result is claimed yet. A real Pixel 8 (API 37) two-hour reading run has started with this fixed Standard app/test pair and the specified private EPUB, using isolated storage, hardware page turns, exact source/anchor verification, background restores, a planned process boundary and model-call monitoring. Its run ID is `5fe05170-bb07-4762-9467-73e4bfb2c344`; completion has not yet been verified. The [post-build source/hash inventory](validation/2026-12-03/reader-stability-pixel8-2h/provenance.json) is retained; it is not an independently signed Gradle input manifest. Do not update this physical device's APK during the run.
