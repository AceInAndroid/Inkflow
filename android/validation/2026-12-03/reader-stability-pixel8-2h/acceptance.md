# Pixel8 physical-device two-hour reader acceptance — 2026-12-03

**Passed on frozen c5743a49 Standard app/test pair.** This does not grant two-hour acceptance to later preference/session/diagnostic builds or complete M0–M7.

Device: Pixel8, Android17/API37, build `google/shiba_beta/shiba:17/CP21.260306.017/15063635:user/release-keys`. Device metadata was read after terminal completion. Host run exited0. Active interval: 2026-12-03T00:47:03.180000+08:00 through 2026-12-03T02:47:53.298000+08:00 (Asia/Shanghai); startup/background overhead is excluded from measured active reading.

| Verified measurement | Result |
| --- | --- |
| Active reading | 7,200,925ms (two stages: 3,600,735 + 3,600,190ms) |
| Actual dispatched turns | 5,353 (2,671 + 2,682) |
| Forward/backward chapter crossings | 284 / 282 |
| Distinct source region | 7 real chapters per stage |
| Background/foreground restores | 118 (59 per stage), exact source anchor/page checks |
| Process restart | 1 host force-stop; old PID absent, new process identity, exact checkpoint digest restored |
| Model calls | 0; calibrated loopback canary and unchanged persisted usage in both stages |
| Crash / ANR | 0 / 0, with available complete process-exit history |
| Memory sampling | 236 PSS/native-heap samples (118 per stage) |
| Peak PSS | 344,322KiB = 336.25MiB |
| Peak native heap | 40,473,696 bytes = 38.60MiB |

Stage0 PSS first→last: 320,948→284,046KiB; native heap28,768,320→33,865,392bytes. Stage1 PSS325,926→247,898KiB; heap31,563,728→27,432,288bytes. The preset PSS budget was **1024MiB**. These observations establish the configured gate; they do not prove absence of leaks or improvement against a before/after performance baseline.

## Method and scope

The user's local 《纳瓦尔宝典》 EPUB was privately provisioned, hash-checked and opened through the native reader. Instrumented page keys drove actual reader navigation; each turn verified visible page/source/CFI anchors. This is automated physical-device stress acceptance, not two hours of manual human reading. The seven-chapter region exercises bidirectional chapter boundaries; it does not claim traversal of all66 chapters, physical touch selection, large-font/foldable/E-INK matrices, TTS or Bluetooth.

The independent host validator was rerun over saved stage/exit reports and again returned `meetsTwoHourGate=true` (`revalidation.json`). Stage1 expected/restored digest exactly equals stage0 checkpoint; PID/start ticks differ. Exit reason10 entries correspond to the intentional force-stop boundaries; neither crash nor ANR was reported.

## Build attribution

App SHA256 `a056f4072bc99affcb2f9d34bf057ed25b52d934fe716d1915676908bea0628b`; test SHA256 `acbface7dacc51cad615c9b8b1dfe22e4834f1bb5a12fa6d369b239613fd3868`. Frozen artifacts reside under `/Users/bingzhang/.codex/artifacts/inkflow/2026-12-03/mystery-reader/`.

The original pre-run inventory names87f53dba plus dirty source. A read-only Git comparison verifies **all605 inventoried files** match committed c5743a49, with no differences or missing files (`source-verification.json`). An inventory is not a signed compiler-input manifest; this attribution does not replace the actual installed APK hashes retained in `result.json`.

## Privacy and cleanup

Only scalar status, geometry, timestamps, hashes and memory/dispatch diagnostics were collected; no source text or model response is committed. The script removed its UUID-owned fixture/bootstrap roots and preferences after terminal completion. A subsequent check verified those exact attested roots are absent. The exact owned input `cache/validation-book.epub` matched the local source SHA256 before removal and is now absent. The original Downloads EPUB, user book library and user preferences were preserved (`device-and-cleanup.json`). Numeric-only private reports remain available for diagnosis.

A read-only post-run cleanup check initially hit ADB nested-shell quoting syntax; no mutation occurred, then the properly quoted check succeeded. The passed long-run result itself was unchanged.

## Reproduce and evidence

Privately provision input and install the matching frozen pair first, then:

```sh
python3 android/tools/run_reader_stability.py --serial 192.168.31.202:40845 --duration 7200 --stages 2 --output android/validation/2026-12-03/reader-stability-pixel8-2h
```

`host-run.log`, `stage-0.json`, `stage-1.json`, `process-exits.json`, `result.json`, `provenance.json`, `source-verification.json`, `device-and-cleanup.json`, `revalidation.json` preserve raw and derived evidence. Later-current-build long reading, TTS lockscreen/Bluetooth, multi-device WebDAV, E-INK/foldable hardware, before/after performance baseline and full M7 platform parity remain separate gates.
