# Flutter full-snapshot profile import (bounded C5 transport slice)

The Flutter full-database import paths now use
`DatabasePortability.createImportSnapshot` through
`DatabaseSyncManager.restoreDatabaseFromFile`: settings ZIP import, the sync
provider's local backup restore, and full WebDAV download. The existing outbound
snapshot sanitizer remains the common privacy boundary. No profile collection,
UI, context projection, provider call, schema, or incremental sync format is added.

The adapter reads local confirmed/rejected decisions without parsing `value_json`
or loading session evidence. It snapshots incoming committed SQLite data with
`VACUUM INTO`, migrates supported legacy staging copies through DBHelper,
validates the v22 privacy layout and all incoming decision clocks
(including losing rows/candidates), then sanitizes and merges only the private
copy. Greater `updated_at` wins; rejection wins equal-clock status conflicts;
equal-clock/equal-status retains local payload. Missing rows and incoming
candidates cannot erase a captured local decision. Opaque values, unknown keys,
creation/update clocks, and rejection expiry survive unchanged, including an
already expired rejection. Candidates, evidence counts/session IDs, and whole
profile action records (including either undo snapshot) cannot enter the
installed database. Unrelated data and supported opaque action snapshots remain.

Non-table/extra/hidden privacy columns, triggers, and additional unique
constraints fail closed. A unique constraint with REPLACE/IGNORE could otherwise
evict a decision during evidence normalization itself. Local-winner insertion
also explicitly uses ABORT with binary key matching, so an imported primary-key
collation/conflict policy cannot silently coalesce distinct local keys. The
closed staging file is securely erased/VACUUMed and integrity checked before
replacement. Preparation failure deletes staging and leaves both sources intact.

Restore validates the staging file before creating a local recovery backup;
replacement/reopen/validation exceptions use that backup. ZIP no longer copies
an arbitrary incoming database directory or its companions over the live one.
Its asset/prefs restoration is still a separate existing flow, not a single
atomic database-plus-assets transaction. The recovery backup is device-local
and can contain local witnesses; it is not the portable projection.

## Concurrency and compatibility limits

Legacy Flutter uses these profile mutation and context boundaries.

- `reading_page.dart` calls `AgentActionService.setProfileStatus` for confirmation
  and rejection. The action service validates authorization and calls
  `ReadingAgentRepository.setProfileStatus`.
- `ReadingAgentRepository.recordProfileEvidence`, `setProfileStatus`, and profile
  undo use `ReadingAgentDao.write`, which delegates to a database transaction.
- `ReadingAgentRuntime` loads confirmed profile values and `langchain_registry`
  projects `confirmedProfileSummary` into existing context.

`ProfileRestoreGate` orders `ReadingAgentDao.write` transactions and full restores
in one FIFO queue in the live Flutter isolate. An earlier writer commits before
capture, so its decision participates in the existing merge. A later writer
waits through replacement, validation and any backup recovery before acquiring
the live database handle. Its status change and undo record then commit together.
If restore removed a candidate, a queued status change for that key receives the
repository's existing unknown-item error. A failed operation releases the queue.

This guarantee covers participating DAO writers and local, ZIP and full WebDAV
restores. Arbitrary SQL writers, other isolates or processes, and cached context
refresh remain outside its scope. `SyncRequestGate` still coalesces sync requests.

The restore manager supplies DBHelper's existing upgrade boundary to the
snapshot adapter. Versioned v1–v21 backups migrate only in the isolated copy,
inside SQLite's upgrade transaction, before v22 sanitation and validation.
Unversioned (v0), future-version, ambiguous privacy layouts, imported legacy
triggers, and failed upgrades are rejected before a recovery backup or live
replacement. Legacy privacy tables and action snapshots are inspected before
migrations can rebuild tables or decode/rewrite JSON. Profile undo records are
dropped before this rewrite, and duplicate JSON keys fail closed.

The isolated migration suppresses live media renames, cover resets, preference
cleanup, and sync-dirty flags. For v1/v2 the old filename-renaming step is skipped
in both stored paths and files; original media names remain usable via the
stored paths (the reader detects EPUB/PDF by file bytes). The v1 Android path
prefix normalization still runs on the copy. This does not test physical-device
media rendering or make ZIP database/assets/preferences restoration atomic.
Ordinary live DBHelper migrations retain their previous behavior.

The low-level adapter without the migration callback still requires v22. A
minimal v22 missing privacy tables remains adapter-compatible when there are no
local decisions; if local decisions exist and the incoming profile table is
absent, import fails rather than creating schema or dropping them. Older backups
predating profiles gain the table through the existing migration chain. The
restore manager retains its required-table/nonempty-library checks.
Default/deletion tombstones, causal ordering/clock skew, global profile deltas,
crash/power-loss atomic recovery, credentialed WebDAV and physical-device UI
acceptance remain outside this slice.

## Verification surface

Real sqflite FFI coverage lives in
`test/service/database_portability_import_test.dart` and
`test/service/database_import_integration_test.dart`. These cover merge clocks
and ties, opaque values, expired rejections, absent/candidate rows, strict layouts,
malformed losing rows and journals, constraint/collation attacks, committed WAL
sources, failure cleanup, actual restore and ZIP extraction, fake WebDAV and a
one-shot reopen failure followed by real SQLite backup recovery. Historical
schema fixtures v1–v21 exercise isolated upgrades across local, ZIP, and fake
WebDAV paths, source-byte preservation, unchanged preferences/media/sync flags,
legacy ambiguity and migration failures, and v18 artifact undo compatibility. The existing
outbound portability, migration, sync and backup-preference suites are retained.
The concurrency regression pauses real SQLite staging after decision capture and
queues a confirmation and a rejection through the repository. It checks that
both writers wait to acquire the live handle and verifies both decisions and
their local undo records after closing and reopening the installed database.

Fresh local verification on 2026-11-30: **186 tests passed**, exit 0:

```sh
flutter test --no-pub \
  test/service/database_portability_import_test.dart \
  test/service/database_import_integration_test.dart \
  test/service/database_portability_test.dart \
  test/dao/database_migration_test.dart \
  test/service/sync/reading_agent_sync_service_test.dart \
  test/service/sync/sync_request_gate_test.dart \
  test/service/sync/reading_activity_coordinator_test.dart \
  test/service/sync/self_hosted_progress_sync_transport_test.dart \
  test/config/prefs_backup_test.dart \
  test/config/prefs_backup_credentials_test.dart --reporter expanded
```

Targeted analysis: **no issues**, exit 0:

```sh
flutter analyze --no-pub \
  lib/dao/database.dart \
  lib/service/database_portability.dart \
  lib/service/database_sync_manager.dart \
  lib/page/settings_page/sync.dart \
  lib/providers/sync.dart \
  test/service/database_portability_import_test.dart \
  test/service/database_import_integration_test.dart
```

`git diff --check` also passed. Verification used the installed Flutter binary
at `/Users/bingzhang/Documents/flutter/flutter/bin/flutter`, real sqflite FFI,
temporary databases, mocked path-provider directories and file-backed fake
WebDAV. No credentialed network access, application data modification, native
Android/iOS edits or commits were performed for this slice.
