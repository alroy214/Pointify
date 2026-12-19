# Authoritative gallery ready receipt, Review only

Scope: existing trusted Expert publish, hide and restore drafts. The exact
final canonical transaction also writes a private reverse operation
authority and an expected-version per-cursor latest pointer. The authority
contains the canonical owner, immutable Auth generation, approved digest and
publication reference privately. The public-safe operation continues to
contain only opaque identifiers and ready state. No client access or new
Firebase Rules/IAM are granted.

After a bounded #387 wait, an authorized trusted Preview read-only WIF
consumer can call `authorize_current_ready_operation`. It only yields a
boolean: no raw IDs/private data leave the call. One snapshot verifies
matching ready/reverse/pointer, current owner generation, both erasure
operations/fences, live markers, policy, approved digest/current canonical
status and state. It reads no PNG/GIF bytes. The exact Firestore update
versions of canonical, ready record, authority and pointer must agree;
if the provider/emulator doesn't attest a common transaction version it
fails closed. This conservatively denies even an unrelated canonical
edit until a new authorized operation; it does not equate timestamps if
an independent writer can reproduce visible state. The same guard must
be run just before accepting current PR/public output. An old wait,
or this boolean alone, is never authority to replay old render data.

No ordinary user-facing per-cursor canonical delete exists in the current
app: ordinary Vector and Expert expose hide/restore. Physical deletes in
`FirebaseSparkCanonicalVectorStage` and `FirebaseSparkExactExpertCommit`
are tied to existing fenced account erasure rules and fresh consent.
Do not use those permits to manufacture a new standalone cursor deletion
or interpret a missing source row as authorization to retire arbitrary
assets. Those existing canonical deletes are observed by the general
provider event plan, but no operation-aware delete has been added.

This is a draft bridge-side contract, not an enabled writer or output
workflow. No IAM, private rule, app, secret, deployment, renderer or
hourly change. The #387 wait-only job still does not publish; live
version agreement and safely integrated creator/asset retirement remain
prerequisites.

## Bounded wait handoff

The isolated workflow wait-only job now calls this authorizer after the exact
receipt becomes ready. Its transport is separately read-only: Begin only
with readOnly options, exact batch GETs and rollback, never commit. It
does not turn a ready receipt into a reusable permission or workflow output;
it prints only `authoritative-ready` or `deferred`. A stale canonical version,
superseded pointer or missing evidence yields no publication. The job and
command require the existing explicit default-off variable. An operation
input cannot enter the no-input legacy publisher, even on success. The
existing cron and no-input recovery behavior are unchanged.
