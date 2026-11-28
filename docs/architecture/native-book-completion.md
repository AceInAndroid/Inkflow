# Native book completion: local C3 contract

Updated 2026-11-29. The C3 completion slice in
[reading-loop-closure-gaps](../todo/reading-loop-closure-gaps.md) now has a pure
core policy, a native v22 Artifact adapter and an explicit Book Hub flow, subject
to the [native AI contract](native-ai-contract.md). Integration acceptance is
tracked below; this slice does not deliver the whole M5 reading loop.

## Reused boundaries

`ReadingOutcome`, `BookMaterial`, `BookMaterialSource`, `ReadingContextSnapshot`,
`ClosurePolicyRegistry`, `BookWikiProjector`, `NextReadingActionResolver`, and the
portable `ReadingAgentDelta.bookKey` remain the shared domain contracts. No new
outcome store, provider, task, scheduler, journal, or dependency is introduced.
The only new persistent concept is a versioned completion payload for the
existing v22 Reading Artifact table. The current Wiki category registry is not
changed; it will not display this new kind automatically.

`NativeReadingActions` owns the production writes through its existing
transaction, conflict checks, before/after journal and 30-day undo policy. The
core module produces values for that boundary and cannot perform writes itself.

## Core API

The implementation is
`android/core/src/commonMain/kotlin/com/aceinandroid/inkflow/core/ai/BookCompletionArchive.kt`.

- `BookCompletionBinding.capture(bookId, bookMd5, sourceHash, snapshot, anchor)`
  canonicalizes the existing portable MD5 book key and SHA-256 source hash.
  `validate()` requires positive local book identity, canonical keys, a finite
  progress boundary, exact chapter/character coordinates, and a nonempty sourced
  anchor at or before that boundary. The adapter must resolve the anchor/CFI,
  verify its exact text against the real source and compute the hash itself.
  A well-formed hash or CFI string is not source verification.
- `BookCompletionPolicy.preview(input, userSummary, now)` produces a deterministic
  `BookCompletionPreview` containing a `BookCompletionDraft` and the existing
  `NextReadingAction`. It has no clock or I/O; `now` is epoch milliseconds supplied
  by the caller. The summary is explicitly user-authored, not generated text.
- `complete(displayed, fresh, expected, current, authorized, now, mutationAt = now)` reprojects fresh
  inputs and requires equality with the preview the user confirmed, including
  source, exact snapshot, outcome versions/statuses, materials and next plan.
  If a card becomes due and changes that plan, the preview must be refreshed.
  It also requires an exact expected/current archive match. A first completion
  creates revision 1; an existing archive must first be explicitly reopened.
  Actual action time drives card eligibility and completion time; a separate
  monotonic mutation time may exceed it after a future-dated sync row/tombstone.
  That mutation time never extends the action journal's real 30-day expiry.
- `reopen(expected, current, binding, authorized, now)` changes only the payload
  state to `reopened`, retaining the captured draft, statuses, completion time
  and plan. Recompletion captures a fresh confirmed draft under the same stable
  archive identity. The live outcome rows remain the source of current truth.
- `undo(change, current, binding, authorized, now)` accepts a **trusted existing
  action-journal** before/after pair and rejects stale current state. Undo of an
  update restores the prior payload with a new revision/update time. Undo of
  first creation proposes deletion. This function does not establish that a
  journal entry is genuine, unexpired, or still authorized.
- `visible(archive, binding)` returns the historical preview or `null`. It fails
  closed for unknown payload schema/state, changed book/source, invalid payload,
  or a position before the captured snapshot, including equal progress with an
  earlier chapter/character offset. The historical plan is not a live action:
  call `preview` with fresh live outcome rows to compute the current next action.

Transitions return `BookCompletionChange(before, after)` only. Every transition
requires its own explicit authorization. Invalid inputs throw
`IllegalArgumentException` with fixed diagnostic categories, without interpolated
book text. Update timestamps must be strictly later than the existing row and
revision overflow is rejected. Supplying values to this pure API is not an
application authorization mechanism; the action service owns that check.

## Safety and retention

A preview copies safe outcomes in deterministic kind/ID order and safe active
materials in the existing projector's source-progress/ID order. It uses the
captured progress **and** chapter/character bounds. Source-free goals are kept,
matching the existing next-action policy; other outcomes require a safe source.
Malformed, foreign-book, unread, unknown-kind or inactive material rows are
excluded without modifying or deleting the original rows. All safe sourced
outcome statuses, including completed, resolved and unknown future statuses,
are retained verbatim. Unknown statuses are not made eligible for a next action.

A pending checkpoint, unresolved difficulty, active card that is not yet due,
and safe active fiction mystery all survive completion and reopening. Completion
never means completing goals, resolving difficulties/mysteries, reviewing cards,
or consuming checkpoints. Active mystery metadata is retained without inventing
a resolution or a quiz. Knowledge/fiction policy priorities remain those of
`NextReadingActionResolver`; no parallel scoring rules are introduced.

There is a combined 512 retained-item budget, a 256,000-character retained-text
budget including metadata/snapshot/anchor, and a 10,000-character user-summary
limit. Duplicate retained IDs within an outcome/material list and oversized
drafts are rejected, not truncated. Inputs are copied, including nested source
and story lists, so later mutations of caller-owned input lists cannot change
the displayed draft. Separate outcome/material namespaces may share an ID.

The archive is hidden until the **whole captured snapshot** is safe, even when
its anchor is earlier. Completion at less than 100% is permitted with explicit
confirmation and safe sources. Reaching 100%, opening/closing panels, preview,
reopen and undo never change reading progress and never invoke a model. This
module has no gateway, provider, database or task dependencies.

## Existing v22 Artifact mapping

`NativeBookCompletionRepository` verifies the current book and actual source,
canonicalizes incidental selection/context out of the captured snapshot, and
uses a strict versioned JSON codec. There is no database migration. The action
service maps the payload into the existing row as follows:

| Existing Artifact field | Completion value |
| --- | --- |
| `id` | `archiveId(canonicalBookMd5)`, `native.book.completion.v1:<md5>` |
| `book_id` | current local book ID, remapped at sync import |
| `module_id` | `reading.completion` |
| `artifact_kind` | `reading.book_completion` |
| `schema_version` | 1; validate raw row **before** decoding payload |
| `payload_json` | `BookCompletionArchive` fields, including captured binding, draft and historical plan |
| `epistemic_status` / `created_by` | `userReflection` / `user` |
| `status` | `active`; independent of payload `completed` / `reopened` |
| source CFI/text/chapter fields | verified captured binding anchor |
| `source_progress` | captured anchor progress |
| `visible_from_progress` | at least captured snapshot/source progress; preserve a stricter synced envelope, and require it within the current verified cursor; exact chapter/offset checks remain mandatory |
| timestamps / ingestion fields | action-service timestamps, original creation time retained on updates; existing provenance rules |

The identity namespace version (`v1` in the ID) is not a payload revision or a
schema-version counter. It stays stable across reopening, changed positions,
local book-ID remapping and payload revisions. A future schema change must not
create a second current archive merely by changing this prefix. The source hash
is separate: a different source must be rejected for this existing slot rather
than silently reusing its content or overwriting it.

The adapter must preserve unknown raw schema versions, payload states, kinds
and Artifact lifecycle statuses as opaque data; do not replace them with an
empty draft. `BookMaterial.version` is a domain revision, not an Artifact schema
version. The existing Wiki projection does not carry raw `schema_version`, so
it is not a sufficient archive decoder. `BookCompletionArchive` models only the
payload, not the raw Artifact lifecycle/status envelope. Non-active or unknown
Artifact lifecycle statuses must be refused before invoking this policy.

Domain outcomes/materials contain local book IDs, but the portable payload
omits them. Decoding injects the receiving local book ID consistently into the
binding and nested records; numeric local IDs never become portable identity. Existing Artifact delta sync
and tombstone rules remain authoritative. If undo deletes a newly created
archive, the action adapter must also write the existing `artifact` tombstone
in the same transaction; plain deletion could otherwise resurrect via sync.

## Native action and UI integration

`NativeBookCompletionRepository.prepare` re-reads book identity, SHA-256 source,
persisted progress/chapter/offset and actual source quotations/CFIs. Archive
outcome projection retains safe known kinds with every original status, including
future statuses; interactive recommendations still use the existing stricter
projection. Retained material/outcome sources are checked against the actual
file again. Unknown schema/state/lifecycle/nested fields refuse display and
mutation while retaining the raw row. Raw before-image hashes reject concurrent
changes even when parsed domain values happen to match.

`NativeReadingActions.completeBook` reassembles and compares the displayed
preview in the existing transaction. `reopenBook` is separately authorized.
Only the Artifact row changes; live goals, cards, difficulties, notes and reading
progress remain unchanged. Undo compares the exact journal after-image, checks
actual current source/cursor and real 30-day expiry, and uses a fresh revision
for restoration. Undo of creation emits the existing Artifact tombstone in the
same transaction. The existing sync merge's conservative visibility envelope
survives reopening, recompletion and undo. Future sync timestamps influence row
ordering, not card due time, completion time or journal lifetime.

The Book Hub Records entry offers a user-authored summary and preview, followed
by processing pending items, retaining them and completing, or cancelling.
Historical summaries/statuses/next plans are displayed as captured history;
reopening requires a separate confirmation. Existing action-history undo stays
available. Opening, previewing, completing, reopening and undo invoke no model.
The whole external reader snapshot still invalidates stale UI state even though
the stored binding excludes incidental selection/context.

## Verification and remaining acceptance

The initial pure foundation passed 26/26 targeted tests and 292/292 unfiltered
core tests. After clock/sync review, build60 passed the 28-test completion suite
and built standard app/test APKs. Its 12 native action/database tests passed on
API31 in 0.527s, including actual EPUB CFI, stale source/outcome/row refusal,
unknown envelope/payload handling, portable IDs, reopen/undo, actual sync merge,
tombstone non-revival, conservative visibility and future sync time/real TTL.
The exact immutable pair is recorded by the parent integration report.

Final integration65 passed unfiltered core294 and both Android JVM300 suites,
both app/test APK builds and strict lint (136 warnings/6 hints per flavor, no
errors or missing translations). Four-language key/placeholder checking passed
for897 base resources. Its native action suite passed14/14 on API34, including
actual incremental transfer to a different receiving local book ID, tombstone
non-revival and native ZIP restore plus undo. Matching standard API31 passed9/9
opt-in Book Hub UI cases in46.609s, with a calibrated network canary, unchanged
model usage, cursor/source/status preservation, four-language compact controls,
summary/history/undo and stale-context/book invalidation. The preceding build60
UI result remains8passed/1failed: editor input targeted Hub search before the
Dialog was active; the final fixture verifies editor focus, field readback and
the actual stored summary. No outcome/status/source assertion was removed.

Matching final full-order runs passed on API31 standard (312 passed/40 skipped)
and API34 fullOcr (316 passed/36 skipped),352 tests each, zero failures. Both
include all14 completion actions and6 archive projection tests. The separate
API34 opt-in UI suite also passed9/9. Further reader endurance acceptance remains
in progress.
Real WebDAV transport, physical multi-device behavior and broad M5 lifecycle/action
routing remain open. Passing these local suites does not establish full M5
completion. Exact build/source/APK hashes are in
[integration65](../../android/validation/2026-11-29/integration65/build.json).
