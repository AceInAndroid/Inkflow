# Real media notification readiness regression — 2026-12-03

**Pixel8/API37 system TTS:9 passed,1 conditionally skipped,0 failed in16.746s.** Both flavor test APKs build and strict lint reports zero errors/MissingTranslation. Production narrator/service/app APK bytes are unchanged from d88a1f61. `installed-pixel8.json` independently reads back the installed app/test hashes.

## Test correction

The media-control test used a title-only notification readiness check followed by action index0. Startup PREPARING exposes Stop at that index; PLAYING exposes Pause. The test now waits for the expected localized notification phase **and complete control labels**, captures one matching notification, and sends from that same object. This checks the intended user action rather than accidentally issuing Stop. The original10s playback-state waits remain unchanged. Initial notification readiness still has5s; paused/resumed publication now each has its own bounded5s readiness check instead of an immediate read of asynchronously published notifications. The state/command failure trace remains bounded and excludes arbitrary text.

A new real-engine regression starts the media service before speech, verifies the PREPARING Stop-only layout with narrator READY, then explicitly starts real playback and waits for PLAYING Pause/Stop. Sending the previously captured PREPARING action actually transitions the narrator back to READY, demonstrating it executes Stop, never Pause. This deterministically establishes the old test assumption was invalid. It does not reveal which PendingIntent was selected in the uninstrumented original failure.

## Attribution and limits

The [original failure/replays](../tts-pixel8/acceptance.md) remain unchanged. The readiness defect is corrected and directly covered; **the original failure's exact cause is still unproved**, and no production-player fix is claimed. This successful bounded run cannot prove absence of every media race, audible quality, source-linked range/highlight following, locked-device display or physical Bluetooth commands. The sole skip requires a device without an installed speech engine.

Tests restore narration/online settings and disable the configured online provider during execution. No model request, external model credentials, private book text or unrelated phone operation is added. Both APK flavors compile, while this new engine runtime test ran on Standard only.

`build-lint.log`, `pixel8.log`, `install.log`, `results.json`, `provenance.json` and `installed-pixel8.json` hold final evidence. `initial-command-path.log` retains a host invocation error from attempting ./gradlew at repository root; no compiler or device operation ran in that failed command. The corrected build from android/ passed. APKs: `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/tts-readiness/`.
