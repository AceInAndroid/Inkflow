# Explicit fragment self-test executor

December 4, 2026. Generation executor implemented; device acceptance pending; this document is an
extension contract, not a completed M5 or coach acceptance claim.

The existing native scheduler already dispatches registered task executors from
`NativeBookGenerationService.run` (for example note organization). Fragment
self-tests use that same dispatch, `ReadingTaskRepository`, queue mutex,
`NativeBookRequestExecutor`, persistent gateway preflight and authorized action
journal. No page-owned model call, second provider pipeline, table or sync service
is introduced. The coach Agent remains disabled.

The initial explicit operation covers the **first bounded fragment of the most
recent eligible completed narrative chapter**. It is not a whole-chapter quiz.
Planning reads local sources only. Confirmation freezes a v2 read-boundary grant,
file identity, exact chapter and first canonical chunk, source progress and the
shared output contract version. Unread/selected/whole-book grants are invalid for
this workload. Pending tasks restore paused; only explicit resume can send again.
Each task UUID is a new attempt; completed-task checkpoints are never inherited.

Every transport attempt rechecks task revision, source identity and actual read
boundary. Context for this workload contains only its supplied fragment, no local
material pack, history or selection/preceding excerpt. A malformed output permits
one correction on the same provider and scope. The shared strict parser resolves
all three questions against the frozen source. The action boundary recaptures the
source within the result/checkpoint transaction. A task pause/source change cannot
commit late results. Failed correction preserves the task and safe point.

The additive v22 adapter is separately specified. Stored question IDs, option IDs
and exact Evidence must survive legacy text-answer roundtrips. Generation is an undoable local action and never changes mastery or reading
progress. The user-facing exercise UI and explicit answer-saving action are not
implemented in this increment. Unknown/future rows remain opaque, never executable.

Validation and untested boundaries for this increment are recorded in
[`self-test-executor/acceptance.md`](../../android/validation/2026-12-04/self-test-executor/acceptance.md).
