# Installed Preview account deletion: one complete acceptance run

This app candidate expects the owner-specific server contract below. Nothing in
the APK grants administrative Firestore or Firebase Auth privileges. Do not
enable the live contract from a local inspection, an APK build, or this document.

- The Preview Application configures its owner-bound deletion runtime on first
  work or Community access. Ordinary editions do not load it.
- Authentication and final confirmation are distinct. All authenticated owners
  with a supported reauthentication method can request deletion, even before
  email verification or creation of any trusted proof. Existing prepared owners
  retain the atomic admission/freeze path. Otherwise the owner creates a paired
  `preparing` operation and opaque in-process receipt with fresh Auth. This is
  durable consent, not permission to delete or evidence of completed cleanup.
- A trusted automatic processor still needs to validate the exact Auth
  generation, inventory all owned data, fence privileged writers, and promote
  the same operation/receipt to `requested` with the original request time and
  exact inventory/freeze revisions. The native worker will wait until these
  checks succeed. Do not deploy the preparation intake without this processor;
  the new operation fences ordinary access and would otherwise strand users.
  The current change does not implement that trusted processor or relax any
  existing cleanup-stage evidence requirements.
- Accepted consent closes ordinary Community use immediately in this app.
  Firebase Auth remains available only for the owner cleanup and the final
  owner-initiated Auth delete. WorkManager adopts durable pending receipts after
  restart; missing inventory or Firebase failures must not report success.
- Cloud removal and public readbacks precede Auth deletion. A successful SDK call
  is an Auth acknowledgement, not the separate acceptance observer's independent
  evidence. An ambiguous Auth attempt remains pending for reconciliation.

## Server-owned documents expected by this candidate

Alongside all existing #218 owner/readiness, scope, freeze, and auth-attempt
records, install the candidate rules in the actual Preview ruleset **only after
review**. For the exact operation key and the reviewed disposable generation:

- `accountErasureRuntimeInventories/{operation}`: exactly `schema: 1`, `uid`,
  `createdAtMs`, `operation`, `state: complete_fenced_owner_inventory`,
  `revision` (64 lowercase hex), sorted unique `expertPublicIds` (max 40, each
  64 lowercase hex), and sorted unique `expertOrigins` (max 2, exact normalized
  HTTPS origins from trusted Preview configuration). Origin-less sealed
  inventories authorize only an empty Expert public-ID set. Current app
  configuration uses just its one configured canonical Expert origin; if the
  live owner can publish through more origins than that, do not mark ready.
- `accountErasureRuntimeVectorAbsence/{operation}`: exactly `schema: 1`, `uid`,
  `createdAtMs`, `operation`, `clientReceipt`, `inventoryRevision`,
  `state: independently_verified_absent`, and Firebase timestamp `observedAt`.
  Trusted Preview verification must produce it after the exact request starts
  and after independent direct-vector-public-link and cache checks. Never mint
  this document based on the owner's device, a missing Auth token, or catalog
  absence alone. It must refer to the exact admitted inventory revision.

Do not use a real account. In one installed-app run with a dedicated Firebase
Preview disposable account, begin from the active in-app Account screen, cancel
once (no request), reauthenticate and confirm once, confirm pending state and
ordinary Community sign-out, restart the app in the same run, then
independently observe covered Firestore/public data and exact Firebase Auth
generation disappearance. The authorized test observer must verify another
owner and an already saved local copy are unchanged. This run is not ready
until the protected live test environment and a complete verified owner
contract are actually configured.

The application owns orchestration, durable progress, retry and completion.
After all scoped online absence checks, the exact successful Firebase Auth
self-delete RPC and its durable local acknowledgement finish native work.
No extra operator-written completion receipt is necessary for that path.
A missing local session alone is not success. An independently verified
server receipt, when available, remains an additional recovery observation.
Independent Firebase verification remains mandatory for the E2E acceptance
test, not a manual production step for each user.

The owner has explicitly selected an app-driven Spark implementation, not
a new server or privileged credentials in the APK. The remaining preparation
must therefore be redesigned around owner-scoped Firestore rules and
authoritative discoverable ownership records. The existing administrative
proof schemas and legacy inventory cannot be truthfully populated by an
unprivileged client under current rules. Do not deploy the preparing route
until the replacement native cleanup covers every owned scope, including
unverified accounts and historical attribution. This is an explicit open
implementation dependency, not a successful deletion result.

## App-owned preparation checkpoint

The native WorkManager path now invokes `FirebaseSparkNativePreparation` for the exact pending owner and receipt. It reads Firestore directly with the owner's Firebase ID token, using metadata-only projections, paginated owner queries, and exact account quota keys. It writes a receipt-bound local no-backup candidate inventory across profile/handles, vector roots/leaves, authored social, current/legacy Expert publications, jobs/quotas, curated/visibility and backup scopes. Failed queries remain unresolved, not empty. No client-generated proof or promotion is performed. Existing prepared operations skip this discovery and retain their existing runner.

Rules and indexing are still required before this route can be deployed: authorize each narrow owner query, maintain and migrate actor attribution for historical social records, resolve genuinely unattributed legacy media, and establish complete writer closure and orphan/history coverage. The client inventory is not an authority. Cleanup from the new plan and its transition to the existing cleanup stages are not implemented in this checkpoint. Do not deploy the preparation intake alone.
