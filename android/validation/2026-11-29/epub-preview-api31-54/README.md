# API31 reviewed preview and real menu regression

Recorded 2026-11-29. `result.json` records the exact installed app/test APK
SHA-256 values for two sequential runs on the same pair: six explicitly opted-in
isolated preview/fragment tests and two ordinary real-reader menu tests.
No skips or failures occurred in those two final targeted runs. This is not the
whole instrumentation suite, API34, long reading, real-book formula fidelity,
physical E-INK, or the full screen/theme/language matrix.

The ordinary menu path opens the actual contents section, chooses an original
table, observes its local WebView content, goes back to the picker, and closes to
the native reader. The persisted exact CFI/offset and device engine are unchanged,
and a model canary records zero requests. Isolated pixel/cancellation tests use
`NativeReaderStabilityRunner` with both explicit opt-in arguments; running them
with the default runner without those flags only skips them.

Earlier apparatus failures remain recorded in `prior-fixture-failures.json`. On
API31 a touch-mode setter alone did not prepare this ViewRoot for keyboard input;
an additional `requestFocus` attempt also failed because the text-only Compose
hierarchy has no eligible focus child. The corrected fixture sends one actual
non-paging TAB, proves automatic reading still advances and no page event was
recorded, then injects exactly one PAGE_DOWN down/up. It retains real Window
delivery, consumed-key transitions, saved-offset and stopped-timer assertions.
No production input handler or model policy was changed for these fixture fixes.
