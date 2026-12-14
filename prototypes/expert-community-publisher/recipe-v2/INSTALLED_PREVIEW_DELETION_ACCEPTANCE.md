# Installed Preview account deletion: one complete acceptance run

This app candidate expects the owner-specific server contract below. Nothing in
the APK grants administrative Firestore or Firebase Auth privileges. Do not
enable the live contract from a local inspection, an APK build, or this document.

- The Preview Application configures its owner-bound deletion runtime on first
  work or Community access. Ordinary editions do not load it.
- Authentication and final confirmation are distinct. The button remains
  unavailable unless a fresh Firebase owner-fence record and a sealed inventory
  match the authenticated account generation. Submission checks the owner fence
  again, reads the already-existing inventory proof inside the same transaction,
  atomically journals the pending receipt and exact inventory revision and freezes the identified V2 slot/job writers.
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

A trusted independent observer can complete the opaque receipt after confirming
all Firebase Auth and server-side acceptance facts. Its exact document is
only `{state: "verified_deleted"}`; the owner client still cannot write it.
The pending WorkManager job checks this exact online receipt, including after
an SDK deletion acknowledgement. The foreground stops showing pending only
when its own receipt is terminal online and Firebase Auth is signed out.
