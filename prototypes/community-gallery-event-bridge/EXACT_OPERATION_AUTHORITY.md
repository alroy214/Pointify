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

## In-memory event gallery preparation (separate opt-in)

After the wait and exact authority pass, an additional independently
default-off flag can exercise the existing newest-three package and preview
stage in memory. A second read-only consistent snapshot rechecks current
exact operation and canonical/selection state before building any package.
It refuses a hidden wake target even if a stale candidate lists it, and
checks every selected owner's current generation, erasure operations,
fences, visibility and published time. Unsupported/incomplete/invalid
input does not produce a partial bundle. A restore uses the existing
snapshot packager; no previously captured image is replayed.

The read-only Preview transport permits the existing scoped public latest
Vector/Expert queries and exact trusted-job join only while the extra flag
is on. No collection query outside that reviewed stage shape, Firestore
commit, GitHub artifact/output, GitHub code/release write, checkout change,
or publication. The build result is discarded. Creator alias/inventory and
actual asset retirement are independent. Existing no-input publisher and
cron remain unchanged.
