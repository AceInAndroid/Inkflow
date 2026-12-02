# Android reader and physical transfer checks — 2026-12-01

Reimporting identical bytes now restores a missing book body to its original private path. The active book row retains its ID, progress and bookmarks. The real-book transfer fixture skips unrelated records with missing files when comparing imported file hashes.

- API 34 emulator, fullOcr. The regression test reproduced the missing body on the previous APK. An intermediate hard-link approach failed with EACCES. With same-directory rename the three BookStore tests passed, including a second duplicate import after recovery. The original cause of the missing file in the earlier library remains unknown.
- API 34 emulator, fullOcr. The specified EPUB passed loopback upload, duplicate detection, hash verification, TOC, search, saved position and reader UI checks.
- Physical 3917JR, API 29, fullOcr. The host uploaded the specified EPUB twice to the app over WiFi. Both POSTs returned 201. The instrumentation test passed its SHA-256, deduplication, TOC, search and CFI checks. The physical run exercised transfer and parsing. The reader UI was exercised on the emulator.
- Physical streaming UI. Two attempts timed out looking for Library before the send step. The first observed display state was off with the keyguard visible. The second followed a wake and dismiss request. The live UI answer remains unverified.
- Both debug variants built and their unit-test and lint tasks succeeded. The shared JVM suite task succeeded during the first build. Full instrumentation and cross-protocol whole-book generation remain open.

The physical device reported a secure lock screen after the UI attempts. On the API 34 emulator, both configured LAN providers then completed the registered gateway diagnostics in one attempt each with positive output token counts. The first-session streaming UI test passed on the same emulator against the live model. The passing UI run used a synthetic book.

Flutter full restores now serialize participating reading-agent writes from capture through install, reopen and recovery in the same isolate. The integration regression queues confirmation and rejection during restore and verifies their decisions and undo records on a reopened SQLite database. The integration suite passed 38 tests.

A fresh physical API 29 Anthropic whole-book run failed generation validation after 5 completed transport attempts. The fixture retained 3 of 63 checkpoints and verified their integrity. The safe projection contained one item. The device kept the isolated task for explicit recovery.

## Reader verification

- API 34 emulator, standard debug app. The isolated run of the specified EPUB recorded 7,201.857 active seconds, 5,684 turns, 118 foreground restores, one verified process restore, zero model requests, zero crashes and zero ANRs. Peak PSS was 239,638 KiB. The fixture cleanup passed. The archived app hash matched the standard APK on disk before the integrated rebuild. The instrumentation APK is identified by its recorded hash. Exact source revision for the pair was not independently verified. [Result](validation/2026-12-01/reader-stability-2h/result.json) and [exit history](validation/2026-12-01/reader-stability-2h/process-exits.json).
- An earlier fullOcr run on a shared emulator ended after 400.445 active seconds and 253 turns. Android recorded `PACKAGE UPDATED` for the reader process. Physical long-reading remains open.
- API 34 emulator, standard. The two touch regressions passed together. They covered long press, both selection handles, explicit extension and retraction across a page, exact text and range CFI persistence, and reopening the saved highlight. The first extension test attempt captured the previous page before the new page was available to accessibility. The passing runs polled for the new page. Edge dwell, E-INK hardware and other screen classes remain open.

## WebDAV verification

The opt-in standard JVM test passed against authenticated HTTPS Apache `mod_dav` on loopback. The test covered authentication, nested collections and UTF-8 names, PROPFIND, conditional updates, weak and stale validator rejection, and downloaded byte equality. Full restore and multi-device synchronization remain open. Run `python3 android/tools/test_apache_webdav.py` on macOS to start a disposable server and rerun the test.

## Integrated Android build

Shared JVM tests passed 348/348. Each Android flavor passed 303 JVM tests with one opt-in Apache test skipped in the default run. The separate Apache run passed 1/1. Both debug app and instrumentation APKs built. Both lint XML reports contained no errors and no missing translations. On API 34 standard, 18 targeted instrumentation tests passed across book generation, cross-page selection and touch highlight persistence.

The default instrumentation suites on API 31 fullOcr and API 34 standard both reported `OK (423 tests)`. This runner count includes conditional skips. Both suites covered native EPUB touch selection, cross-page extension and QueryBack. These suites ran before the later concise-correction prompt limit. Both app APKs then rebuilt with that limit, both lint tasks succeeded, and the same-provider/source grant check passed on physical API 29 fullOcr. A final run using the rebuilt app and test APKs reported 363 passes, 60 conditional skips and zero failures on each emulator.

The first valid Anthropic resume on physical API 29 preserved the three existing checkpoints and reached 4 of 63 before another JSON validation failure. All four network attempts completed. The fixture and checkpoint integrity were verified. [Safe resume report](validation/2026-12-01/book-generation/anthropic-resume.json).

## Final build localization and performance

On API 34 standard, all 12 app-language, localized-screen and media notification checks passed at the default phone size. The four localized-screen checks also passed at 360 dp with 1.3× system font scale and at 960 dp. These checks exercise visible controls and capture app screens.

The first performance run on the API 34 emulator confirmed eight opens and timed out on the ninth while waiting for a stable visible page and saved anchor. The repeat completed 20 bookshelf opens and 100 page turns on the same 100,000-character synthetic chapter. The first fixture open took 3.737 s. Subsequent opens had a 1.984 s p95 and hardware-key turns had a 2.540 s p95. Both attempts preserved existing book positions and left AI usage unchanged. The first fixture open was measured in an existing process. A subsequent comparison used the Nov 30 integration100 standard app on the same emulator with the same instrumentation APK and protocol. Baseline p95 was 1.990 s for subsequent opens and 2.534 s for hardware-key page turns. Current p95 changed by −0.27% and +0.24%, respectively. This comparison covers the synthetic chapter. A real-book comparison and a process-cold baseline remain open. [Baseline](validation/2026-12-01/reader-performance/baseline.json). [First attempt](validation/2026-12-01/reader-performance/first-attempt.json) and [repeat](validation/2026-12-01/reader-performance/retry.json).

The final standard APK passed the opted-in real EPUB loopback upload and reader check on API 34. This repeated SHA-256 equality, duplicate detection, TOC, search and CFI restoration. The first invocation stopped during setup because the required source hash argument was omitted.

## Subsequent Anthropic recovery result (archived December 3)

The concise-correction build finished the explicit recovery on the API 29 physical device: **63/63 checkpoints**, checkpoint integrity verified, task completed, and **1/1 instrumentation test passed** in 4,939.127 seconds. This attempt began with four preserved checkpoints, recorded 109 completed requests/transport attempts, and exposed 134 materials in the explicitly authorized full view versus nine in the default safe view. The fixture was cleaned up after completion. See the [safe completion report](validation/2026-12-03/book-generation/anthropic-resume-completed.json) and [test log](validation/2026-12-03/book-generation/anthropic-resume-completed.log). Earlier 3/63 and 4/63 failures remain part of the record. This is successful **recovery**, not first-attempt full-book success or a content-quality certification. The provider reports inputTokens=109; that field is recorded verbatim and must not be treated as a reliable measurement of the book's input size.
