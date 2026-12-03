# M7 custom Skill boundary review — 2026-12-03

Read-only independent review of the shared core, Swift bridge/store/UI and tests found no remaining blocking issue in the reviewed snapshot. The reviewer identified silent Skill substitution when a configured facade used a gateway with missing or changed definitions. The final core patch binds the complete prepared Skill definition and rejects mismatches before gateway admission/transport; the 417-test core result includes that regression.

The review checked bounded reads, damaged/future storage preservation, confirmation reread/revalidation, copy semantics, atomic write before publication, Kotlin-to-Swift thrown errors and no passive model calls. No builds or devices were run by the reviewer. Provider sending is absent in the iOS starter and was outside the review. The later keyboard-only UI fix was made after the review; UI acceptance records its separate validation.

An independent documentation worker updated only the native AI contract and iOS README, including the actual region mapping without SG and explicit missing platform capabilities. It ran a scoped whitespace check only.

A second independent read-only review (Zeno) examined the final store, bridge,
manager UI, preparation view, localized copy and their tests after the stable
accessibility identifiers and keyboard dismissal changes. It found no new
concrete actionable issue. It did not run builds, tests, devices or network;
actual rendering remains the separate UI acceptance claim. Later validation
script changes address the foreground menu collection view and minimum host disk
space, without changing production parsing, saving or preparation behavior.
