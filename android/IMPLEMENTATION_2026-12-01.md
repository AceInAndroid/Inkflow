# Android reader and physical transfer checks — 2026-12-01

Reimporting identical bytes now restores a missing book body to its original private path. The active book row retains its ID, progress and bookmarks. The real-book transfer fixture skips unrelated records with missing files when comparing imported file hashes.

- API 34 emulator, fullOcr. The regression test reproduced the missing body on the previous APK. An intermediate hard-link approach failed with EACCES. With same-directory rename the three BookStore tests passed, including a second duplicate import after recovery. The original cause of the missing file in the earlier library remains unknown.
- API 34 emulator, fullOcr. The specified EPUB passed loopback upload, duplicate detection, hash verification, TOC, search, saved position and reader UI checks.
- Physical 3917JR, API 29, fullOcr. The host uploaded the specified EPUB twice to the app over WiFi. Both POSTs returned 201. The instrumentation test passed its SHA-256, deduplication, TOC, search and CFI checks. The physical run exercised transfer and parsing. The reader UI was exercised on the emulator.
- Physical streaming UI. Two attempts timed out looking for Library before the send step. The first observed display state was off with the keyguard visible. The second followed a wake and dismiss request. The live UI answer remains unverified.
- Both debug variants built and their unit-test and lint tasks succeeded. The shared JVM suite task succeeded during the first build. Full instrumentation, a new long-reading run, and cross-protocol whole-book generation remain open.

The physical device reported a secure lock screen after the UI attempts. On the API 34 emulator, both configured LAN providers then completed the registered gateway diagnostics in one attempt each with positive output token counts. The first-session streaming UI test passed on the same emulator against the live model. The passing UI run used a synthetic book.

Flutter full restores now serialize participating reading-agent writes from capture through install, reopen and recovery in the same isolate. The integration regression queues confirmation and rejection during restore and verifies their decisions and undo records on a reopened SQLite database. The integration suite passed 38 tests.

A fresh physical API 29 Anthropic whole-book run failed generation validation after 5 completed transport attempts. The fixture retained 3 of 63 checkpoints and verified their integrity. The safe projection contained one item. The device kept the isolated task for explicit recovery.
