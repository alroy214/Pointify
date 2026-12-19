# Preview Community event-triggered GitHub sync — review contract

The active workflow remains untouched while this replacement is planned.
It currently supports a main-branch `workflow_dispatch` and uses the
existing Preview **read-only** Firestore principal. An Actions run already
has its separate run-scoped GitHub publication capability. There is no
existing Firebase Functions deployment, Eventarc subscriber, or second
unattended Firestore writer established by the repository. No amount of
changing a GitHub cron schedule makes it a Firestore event source.

## What can wake it without touching Render

- A native Firestore on-written trigger can observe the authoritative
  document, regardless which client wrote it. Firebase Functions deployment
  requires the Blaze billing plan. Do not provision Functions, Eventarc,
  service accounts, secrets, or billing for this draft.
- The Android app cannot securely dispatch the workflow itself. A trusted
  bridge can dispatch only the fixed existing workflow on the verified
  main ref, with no private event payload and no credentials on the phone.
  GitHub's workflow-dispatch API needs `Actions: write` for a fine-grained
  principal; arbitrary repository dispatch needs broader `Contents: write`.
  The existing Firestore read-only identity is not upgraded for this.
- A running Firestore snapshot listener would also need a proven existing
  always-on host and durable authenticated delivery. No such approved
  host is established here. A polling task is not a replacement for the
  requested event-driven behavior.

## Event, outbox, retry, and publication contract

1. Observe/create-hints for relevant changes to canonical Vector
   `designs/{id}` and Expert `expertV2PublicMedia/{id}`. Include owner
   visibility marker, account generation, and both erasure
   operation/fence forms when they change public eligibility. Direct
   owner hide/restore and erasure cannot be inferred from the hosted
   Expert publish handler alone. Do not listen to projection outputs
   or GitHub’s own artifacts and form a feedback loop. A true no-op is
   not a new publication. Owner restoration is treated as a reappearance
   of the same approved cursor, not a new ownership or media record.
2. Persist a minimal private dirty/outbox marker before treating a source
   event as accepted. Canonical identity and Firestore commit metadata
   are private; do not forward or log raw IDs, previous hidden bytes,
   or titles. Outbox holds an opaque wake key, source revision and
   pending/lease/attempt state only. Prefer coalescing across events
   and cap batch size; on overflow leave the marker pending rather
   than acknowledging a partial batch. Repeated delivery is safe:
   Firestore does not guarantee order or exactly-once delivery.
3. The trusted dispatcher sends only a wake to the already verified
   workflow, not an authorization to expose a cursor. Protect the
   source/ref and execution identity no matter which event supplied
   the wake. Dispatch accepted does not mean a publication succeeded.
   Every attempt reads current Firestore authoritative visibility, exact
   generation/owner, erasure fences, real publication timestamp, and
   original asset bytes/digest in a consistent verified snapshot.
   Duplicate, late, or out-of-order hints cannot re-add an item now
   hidden. Invalid/incomplete processing neither republishes nor retires
   on the basis of unknown state, and stays pending for bounded retry.
4. Build the complete affected creator inventories (both Regular and
   Expert) and the exact latest three independently; the latter is not
   a creator portfolio. The creator Files heading is the public name;
   title/thumbnail link to the matching cursor's Markdown with two
   separate downloads. Retain the global three-column order: title,
   image, verified Creator Profile, Download. Stage only asset pairs
   proven current and validate uploaded release bytes before referencing.
   Use separate creator and latest-release asset namespaces; don't let
   one pruner retire the other's assets.
5. Use an expected-base normal PR for public Markdown/README. Recheck
   exact live eligibility and supersession immediately before taking the
   staged output, and do not allow a stale or dropped PR to authorize
   release asset changes. Apply source generation checks at the same
   boundary. Retire only exact previously managed files and release assets
   after the current public references are removed and their base is
   confirmed; never prune unrelated release files or claim old Git
   history/downloads are recalled. A pending hide that arrives during
   publication gets a newer reconciliation before being acknowledged.
6. Acknowledge the outbox only after verified main and asset state,
   using a conditional acknowledgment for the processed revision. If
   a newer change arrived, leave dirty and dispatch again. Recovery on
   partial API/PR errors is retryable and never requires replaying an
   event's old contents. Firestore guest asset rules still enforce
   immediate canonical revocation independently of GitHub cleanup.

## Cutover decision

On the current Spark/no new entitlement constraint, there is no verified
event-origin bridge to activate. Keep the working hourly/sanctioned manual
path until a separately approved trigger or narrowly scoped existing
trusted listener is established, its fixed workflow dispatch is verified,
and a real published → hidden → same-ID restored → deleted lifecycle
demonstrates current Markdown/README and exact asset retirement.
Neither this document nor the developer drafts provision any part of
that infrastructure. The browser creator page's own complete current
inventory and durable forward enrollment remain separate prerequisites.

Primary references:

- [Firestore document events and delivery semantics](https://firebase.google.com/docs/functions/firestore-events)
- [Firebase Functions deployment and billing plan](https://firebase.google.com/docs/functions/get-started)
- [GitHub workflow dispatch API](https://docs.github.com/en/rest/actions/workflows#create-a-workflow-dispatch-event)
- [GitHub repository dispatch API](https://docs.github.com/en/rest/repos/repos#create-a-repository-dispatch-event)

## Isolated adapter and present workflow limits

`scripts/community_gallery_event_wake.py` is an offline parser to place
behind an already authenticated provider transport, if approved. It
ignores all before/after document data and returns only the fixed existing
workflow/ref. The opaque CloudEvent-ID replay key is kept private and
nothing from the event reaches GitHub. A caller must still implement
authenticated transport and durable pending/ack; this file has no API
calls and cannot activate delivery. Its tests cover duplicates,
out-of-order changes and production/projection path rejection.

The current workflow already recomputes its latest-three candidate from
a fresh Firestore snapshot. Do not add a second top-three handler. Its
current single gallery stage does not produce a verified complete creator
inventory, and its checked existing visibility helpers should not be
assumed to supply the newer per-item immutable generation and both
erasure-fence proofs. Reuse the creator and current-visibility
reconciliation work only once it is reviewed and available; a harmless
wake does not establish publication readiness.
