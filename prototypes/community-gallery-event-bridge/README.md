# Pointify Preview gallery event bridge (inactive review)

This is a real **Firebase Cloud Functions for Firebase, 2nd generation,
Node.js 22** event adapter, not a public HTTP endpoint or scheduled poll.
Nothing in the root Firebase configuration imports it. It is deliberately
not commissioned on Spark. Node Firebase Functions v6.4.0 documents
`onDocumentWritten({ document, database, retry, secrets, ... })` via
`DocumentOptions` / `EventHandlerOptions`. This review uses this Node
API rather than the Python Firestore decorator whose SDK endpoint currently
emits retry disabled.

## Phone → Firestore → GitHub

The authenticated phone still creates/changes/deletes Firestore documents
under existing Rules. The function trusts the authenticated provider event
transport only, pins project `pointify-community-preview` and database
`(default)`, and allowlists the exact canonical Vector/Expert and owner,
account generation, and erasure-path collections. Creation, hide, restore,
and deletion all use the Firestore document-written event. At runtime it
does not read or log the before/after document payload. Its Firestore
private wake ledger contains only a bounded hashed replay ring, pending
revision, lease and highest dispatched revision. No source paths, owner
IDs, captions, assets or tokens are stored there.

Each event atomically records/claims pending work. Simultaneous events
coalesce under a conditional lease. A failed/expired dispatch is retried
with the event provider's retry policy; a stale lease cannot acknowledge
a newer claim. A successful HTTP response marks **dispatch accepted**,
not a PR, asset or workflow outcome. An ambiguous completion can send a
duplicate after the lease expires; the receiver must always recompute
from current Firestore. Old event content is never replayed. Delivery
retry has platform limits. Keep the existing hourly recovery until the
entire lifecycle (including downstream job failures and PR retirement)
is verified.

The only external call is a no-redirect HTTPS POST to GitHub's fixed
`alroy214/Pointify / community-gallery-hourly.yml` workflow dispatch,
API version `2022-11-28` with payload `{"ref":"main"}`. No alias, document
identifier, event timestamp, event status or user payload is forwarded.
The workflow already supports that ref and fresh global-stage reads.
The existing repo workflow's read-only Firebase WIF principal is unchanged.

## Exact approval and remaining work

The function requires a separately approved Preview runtime identity,
region, a server-only Firebase Secret Manager parameter for the fixed
GitHub workflow dispatch credential, and a default-off enable flag. GitHub
requires Actions write for that dedicated dispatch credential; do not place
it on mobile or any public surface. The private Firestore ledger must
remain unreadable/unwritable to clients under the composed active Rules;
do not assume deny rules override a broad existing grant. ADC has real
Firestore IAM privileges; do not use or widen the existing read-only
runner identity. This draft creates no IAM, secret or new account.

Firebase Functions deployment requires Blaze and independently approved
billing/resource scope; the staged directory does not deploy, connect
to the existing Render service, or activate a cron change. Before
activation confirm exact function region/project, least-privilege runtime,
private ledger denies on composed Preview rules, Eventarc invocation and
retry, and actual current workflow contract. Today's workflow guarantees
neither complete per-creator inventories nor retirement of their separate
assets: integrate and verify those existing review lanes first. Turn off
hourly only after a real publish/hide/restore/delete lifecycle and failure
recovery have been observed. Never infer synchronized from dispatch alone.

Local checks: `node --test bridge.test.js` tests strict event scope and
payload stripping, fixed dispatch request, duplicate/coalesced revision
ownership, expired lease recovery, failed dispatch and replay. No network,
Firestore operation, token exchange, package installation or provider
deployment is exercised by those checks.

References: [Firestore event adapter](https://firebase.google.com/docs/reference/functions/2nd-gen/node/firebase-functions.firestore),
[Firebase parameterized secrets](https://firebase.google.com/docs/functions/config-env),
[GitHub workflow dispatch](https://docs.github.com/en/rest/actions/workflows#create-a-workflow-dispatch-event),
[Firebase plan prerequisite](https://firebase.google.com/docs/functions/get-started).
