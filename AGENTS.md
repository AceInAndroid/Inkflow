# AGENTS.md

This file provides guidance to Codex (Codex.ai/code) when working with code in this repository.

## Feature Map (Read Before Feature Work)

Before adding or redesigning a feature, read
[`docs/architecture/feature-map.md`](docs/architecture/feature-map.md). It is
the implemented-capability index for Reading Agent, Reading Skill, closure
policies, Story Atlas, synchronization, orchestration, and device display
profiles. Reuse the listed service/model boundary and check its explicit
"not implemented" list before creating a parallel feature.

## AOC 8R1 device desktop

Before changing device desktop, Android HOME, frontlight or wallpaper behavior,
read [`docs/devices/aoc8r1.md`](docs/devices/aoc8r1.md) and the AOC desktop
decisions in `DESIGN.md`. The user authorized connected-device acceptance on
2026-11-11; see the dated results in the device document. Future local validation
is offline unless another device session is requested. App testing does not
authorize firmware flashing. Preserve books and original device settings.
Desktop and wallpaper data are device-local;
reuse the existing bookshelf, reader and sync boundaries. The boot logo adapter
has no device writer until entry mapping and pixel orientation are verified.

## AI Architecture Contract (Mandatory)

All new AI capabilities MUST extend the existing Reading Agent architecture. Do
not assemble one-off page logic, provider calls, prompts, persistence, or sync
paths. Before coding, read [`docs/architecture/ai-system-map.md`](docs/architecture/ai-system-map.md),
[`docs/architecture/ai-architecture.md`](docs/architecture/ai-architecture.md),
and [`DESIGN.md`](DESIGN.md).

### Required boundaries

- Submit model work through `AiRequestGateway`/`AiRequest` and the shared runner;
  legacy `aiGenerate*` calls are compatibility facades, not a new integration
  surface. Every request declares a stable `workloadId`, context task, provider
  role, output contract, source scope, fallback policy, and receives a
  `requestId`.
- Use `AiContextAssembler` for budgets, recent-message windows, cached rolling
  summaries, and catalog de-duplication. Never copy/paste large context or
  Tool/Skill/Closure catalogs into a new prompt builder.
- Long or resumable work goes through `ReadingTaskScheduler` with a registered
  task descriptor/executor, checkpoint, cancellation, pause/resume, and safe
  retry behavior. Do not start model work from ordinary page loading, scrolling,
  syncing, or location events.
- Structured output MUST pass deterministic parsing, normalization, and source
  validation. Adapt citations and book text to `EvidenceEnvelope`; preserve
  exact source text, chapter/location, `sourceProgress`, `visibleFromProgress`,
  epistemic status, producer/model, and pipeline version.
- Every AI persistence mutation MUST pass `ValidatedAiMutation` and
  `AgentActionService`, including authorization, current-book/spoiler checks,
  transaction, undo snapshot, sync capture, and projection invalidation. No UI
  or service may write AI tables directly or silently turn a proactive
  suggestion into a write.
- Read-only projections belong in domain query services/ViewModels (for example
  Story Atlas or Book Wiki). Pages render ViewModels and must not access DAOs,
  choose providers, construct prompts, or implement merge/spoiler rules.
- Provider-specific behavior belongs in the provider registry/runner and must
  use declared capabilities and limits. Do not add a provider client inside a
  feature. Local/cloud privacy and fallback behavior must be explicit; local
  extraction failure must not silently upload full text.
- Propagate `requestId -> taskId -> sessionId -> bookId -> actionId` and record
  provider/model/deployment, input/output usage, estimated flag, retries,
  fallback, validation failures, and elapsed time without logging keys or
  unnecessary full text.

### Extension protocol

Adding a reading capability should normally require only a descriptor/registry
entry, domain schema/validator, pipeline stages, projection mapping, and
contract tests. A new book type, Skill, Artifact/Wiki kind, tool, provider, or
task must not require hard-coded branches in the reading page or outcomes page.
Unknown synchronized kinds are preserved and safely ignored by projections.

If a requested feature cannot satisfy these boundaries, stop and document the
gap and proposed migration first; do not ship a parallel implementation.

## Build and Run Commands

```bash
# Initial setup (required after cloning)
flutter pub get
flutter gen-l10n                                    # Generate localization files
dart run build_runner build --delete-conflicting-outputs  # Generate Riverpod code

# Run the app
flutter run

# Watch mode for code generation (during development)
dart run build_runner watch

# Linting
flutter analyze

# Tests
flutter test
flutter test test/path/to/specific_test.dart
```

## JavaScript eBook Renderer (foliate-js)

The eBook rendering engine is JavaScript-based, located in `assets/foliate-js/`.

```bash
cd assets/foliate-js
npm install
npm run build    # Build dist/bundle.js for production
npm run debug    # Start debug server at http://localhost:3000/debug.html
```

After modifying JS source in `assets/foliate-js/src/`, rebuild and restart the Flutter app.

Key files:
- `assets/foliate-js/src/book.js` - Main rendering logic, `getCSS()` for styling
- `assets/foliate-js/debug.html` - Browser debugging with mock params
- `lib/page/book_player/epub_player.dart` - Dart-JS communication bridge

## Architecture Overview

### State Management
- **Riverpod** (`flutter_riverpod`) for most state - providers in `lib/providers/`
- **Provider** for `Prefs` (shared preferences) in `lib/config/shared_preference_provider.dart`
- Generated providers use `riverpod_generator` - run `build_runner` after modifying

### Database
- SQLite via `sqflite` - schema and migrations in `lib/dao/database.dart`
- DAOs in `lib/dao/` (`book.dart`, `book_note.dart`, `reading_time.dart`, etc.)
- Current DB version: 22 (`currentDbVersion` in `lib/dao/database.dart` is authoritative)

### eBook Rendering Flow
1. Built-in HTTP server (`lib/service/book_player/book_player_server.dart`) serves eBook files and foliate-js assets
2. `flutter_inappwebview` loads `index.html` which loads the JavaScript renderer
3. Dart-JS bridge in `epub_player.dart` handles navigation, annotations, search

### Localization
- ARB files in `lib/l10n/` (e.g., `app_en.arb`, `app_zh.arb`)
- After adding/modifying translations, run `flutter gen-l10n`
- Add new languages in `lib/page/settings_page/appearance.dart`

### Key Services
- `lib/service/ai/` - AI assistant integration (Gemini, Anthropic, OpenAI via langchain)
- `lib/service/sync/` - WebDAV sync for books, notes, and reading progress
- `lib/service/tts/` - Text-to-speech with audio_service
- `lib/service/translate/` - Translation services
- `lib/service/convert_to_epub/` - Converts TXT to EPUB format

<claude-mem-context>
# Memory Context

# [anx-reader] recent context, 2026-05-21 3:18pm GMT+8

No previous sessions found.
</claude-mem-context>
