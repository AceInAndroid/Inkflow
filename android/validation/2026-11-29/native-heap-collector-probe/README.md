# API31 native heap collector diagnostic — 2026-11-29

**Diagnostic assertions passed (1/1); the allocated-counter zero was reproduced.**
This is a synthetic allocation probe, not a real-reader endurance or two-hour
acceptance result. Device 5582 was released after export; no further device
operations are part of this offline report.

## Result and calibration

Run ID: `5c81a6f9-507c-47cd-95df-a5d5ab73bca7`. One isolated instrumentation
process (PID **19847**) ran for **540,172 ms**, with **11,884** balanced software
Bitmap allocation/fill/recycle cycles and **1,010** raw samples. Sample sequences
are contiguous, elapsed times are monotonic, and both proc numerical readers
succeeded throughout. JUnit reported **OK (1 test)** in **540.181 s**.

| Observation | Raw evidence |
| --- | --- |
| Initial positive allocation control | An 8,388,608-byte buffer was filled and its last pixel verified; allocated increased by 8,253,616 bytes; nativePrivateDirty increased by 8,220 KiB. |
| Sampling-only negative control | No Bitmap allocations for 20 s; allocated remained positive, from 4,655,056 to 4,964,640 bytes. JSON and collector internal allocations still occur. |
| First allocated zero | 144,877 ms; released sample 260; reuse cycle 2,851. |
| First zero with a verified live buffer | 162,871 ms; sample 293; reuse cycle 3,264; live buffer size 1,048,576 bytes. Both allocated reads returned zero. |
| Same first live-zero sample | heap size 20,807,680 bytes; heap free 9,594,320 bytes; nativePss 6,780 KiB; nativePrivateDirty 6,660 KiB. |
| Zero sample counts | 733 total; 357 while a pixel-verified buffer remained live. |
| Final positive resident calibration | A 67,108,864-byte buffer was filled and verified. nativePrivateDirty increased by 65,576 KiB, while allocated increased from zero by only 23,788,400 bytes. |

All buffers were software ARGB_8888 Bitmaps. The reuse loop fills every buffer,
recycles it in a finally block, and checks the final pixel on live sampling
iterations. Its 40 ms minimum iteration interval is a controlled allocation
workload, not simulated reading. The 540 s duration includes the 20 s negative
control; sustained reuse continued for approximately 520 s.

## Metric boundaries

- Allocated, heap size and heap free are preserved separately in **bytes**.
  They share mallinfo accounting and are **not independent validation sources**.
- `heapSizeMinusFreeArithmeticBytes` is only the named arithmetic result. It is
  not a replacement allocated-byte metric and must not be used to repair a gate.
- MemoryInfo nativePss/privateDirty and selected proc values retain **KiB** units.
  Residency, dirty pages and known object buffer size are not a complete process
  allocated-byte census and have not been relabeled as one.
- The final 64 MiB calibration demonstrates a positive resident response after
  a long zero episode; it does not establish a new acceptance threshold.
- The probe asserts a positive initial calibration, at least 4,000 real reuse
  cycles, a positive final resident calibration, and zero while a verified buffer
  is live. A diagnostic assertion passing means the defect was reproduced.

## Identity and candidate explanation

API **31**, **arm64-v8a**, security patch **2022-08-01**. Fingerprint:
`Android/sdk_phone64_arm64/emulator64_arm64:12/SE1A.220621.001/8752307:userdebug/test-keys`.

The loaded system libc ELF Build ID is
`ba489d4985c0cf173209da67405662f9`; SHA-256 is
`d2b993bd513436a26a298a0876ec8f81ce9996073884568bc37a069fbfd779f6`.
The observable malloc debug properties were empty, and SCUDO_OPTIONS and
GWP_ASAN_OPTIONS were absent from the instrumentation environment. Full effective
allocator runtime settings are not exposed by these public Java APIs. Static
binary markers are identity clues only, not configuration or source-revision proof.

Parent/Aquinas identified an older Scudo secondary-cache accounting defect as a
candidate: reused-block accounting can add less than a corresponding release
subtracts, and a negative aggregate can be exposed as zero. This run's positive
control, cumulative balanced-reuse zero, and live-buffer observations are
**consistent with** that candidate. They do **not** prove that this exact libc
contains that precise source defect or establish its deployed patch status.
A source-to-binary match or a controlled equivalent patched-image comparison
would be needed for precise source attribution. No allocator configuration was
changed for this run.

The accelerated probe reaches zero earlier than the parent-reported Run39
onsets (315.567 s / 279.348 s). Those reading values are external context, not
samples in this bundle. Onset time is workload-dependent; this synthetic probe
cannot replace the actual-reader measurements.

## Evidence files and privacy

- `samples.jsonl`: all 1,010 unmodified completed-run raw samples, **842,018 bytes**,
  under 1 MiB. SHA-256:
  `8d1ecdcdae75b01b42eb79037694e14d7c94f7c2892cff6462aad7d69bdddcea`.
- `summary.json`: raw device summary, zero counts and calibration deltas.
- `analysis.json`: derived timeline, first-zero records, controls, minute
  milestones and raw-sample integrity checks.
- `identity.json`: allowlisted device/allocator identity, observable settings,
  APK and source **hashes only**, and run provenance. Source text is not included.
- `test-result.json`: safe build and instrumentation outcome.
- `superseded-39s/`: 61 unmodified samples, sanitized identity and the explicit
  abort outcome of the earlier 39,078 ms exploration. It was stopped when the
  duration requirement changed and is not final evidence. Its interrupted
  bootstrap cleanup was not completed; the finished run's cleanup succeeded.
- `checksums.json`: byte size and SHA-256 for each evidence file except itself.

Only Markdown and safe JSON/JSONL are included. There are no APKs, libc binaries,
archives, source snapshots, full logs, private filesystem paths, book contents,
provider settings, keys or model outputs. Unneeded command/path provenance was
removed by an explicit allowlist. Raw numerical samples were not rewritten.

## Opt-in reproduction and acceptance status

The new instrumentation test is `NativeHeapCollectorProbeTest`; it requires the
isolated `NativeReaderStabilityRunner`. Instrumentation arguments are:
`exerciseNativeHeapCollectorProbe=true`, a fresh canonical UUID in
`heapProbeRunId`, and `heapProbeDurationSeconds=540` (accepted range 480..900).
It is disabled by default and uses synthetic buffers only. Schedule it on an
exclusive device with a matching standard app/test pair.

No production collector, existing harness, gate or allocator options were
changed. No real-reader two-hour run was restarted. The previous two-hour result
remains failed under its original strict gate; this diagnostic does not turn it
into a pass, skip or alternative memory acceptance. Any corrected collector or
image still needs a separately authorized change and actual-reader validation.
