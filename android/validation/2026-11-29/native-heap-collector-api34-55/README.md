# API34 native heap counter diagnostic, integration55

The isolated 480-second collector probe ran on emulator-5584, API34, with the
exact matching fullOcr55 pair in result.json. Its assertion **failed** with
`native_allocated_zero_not_reproduced`; this result is retained as a failed
reproduction attempt, not converted into a passed test or reading acceptance.

All 898 samples remained positive (minimum5,319,024bytes), including10,657 actual
bitmap reuse cycles. The verified8MiB/64MiB controls had allocated-byte deltas
8,420,240/66,360,352 respectively; residency remains a separately named metric.
This supports trying the unchanged reader collector on this image. It does not
identify the exact API31 allocator source or supersede the failed two-hour39 run.

Raw samples, summary, device/libc identity and exact APK hashes are retained.
No book, credentials, binaries or provider output are included.
