# Native app-owned account deletion: Preview acceptance contract

All signed-in owners can request deletion after fresh authentication and explicit consent, including owners without a verified email, profile, publications, or backup. No account allowlist or manually seeded readiness document is required for the native preparing path. No administrative credentials or new backend are used by Android.

## Android implementation

- The existing owner-bound Firestore transaction journals consent and the opaque pending receipt. WorkManager retains the receipt across restarts and fences ordinary Community access immediately.
- New preparing operations enter the native discovery/cleanup runner instead of the older, per-owner-sealed runner. Previously admitted requested operations retain their legacy recovery path.
- The native runner queries only owned paths on a pinned online Firestore snapshot. An incomplete or denied read remains unresolved, not empty. It validates the path shapes before dispatch and relies on server-side owner checks independently for every mutation.
- Cleanup order: recipe slots, authored stars and reactions/reports/comments and vector payloads, vector roots, legacy Expert parent/catalog/media bundles, V2 media with atomic shared-feed unlink when required, private reviews/jobs/stages/locks and account-only counters, preset posts/entitlements, backups and visibility/member records, profile blocks, handles and profile.
- Star removal on another creator's design uses only a paired single decrement. Shared quota and preset registry assets are never in the plan. Other creators' private interactions are not enumerated or deleted by the owner of a post. Public access to the removed post and its child paths must be fenced.
- New social writes include immutable actorUid, and collection-group index definitions are checked in. Older social documents need their existing authenticated document-key attribution migrated before a query can claim historical coverage.
- Each retry discovers again. Ambiguous commits are not blindly replayed. A second independent online discovery must observe no owned documents before Auth-last. The app calls Firebase Auth self-delete, records the exact acknowledged response locally, removes the local operational inventory, and clears the pending UI. It never infers success solely from a null local Auth session.
- If Auth asks for fresh credentials again, the pending UI offers reauthentication of the same account and resumes the same receipt, without reopening normal access or requesting a second deletion.

## Firebase contract to finish separately

The native path is wired in Android but must not be activated against incomplete Firebase Rules or unverified writer/index coverage. Existing uploaded Preview Rules still restrict a number of native paths to administrator-sealed proofs.

The deployment-wide document `config/nativeAccountDeletion` is a read-only schema compatibility contract: `schema: 1`, `ownerIndexVersion: 1`, `writerFenceVersion: 1`, `publicReaderVersion: 1`. All are integers. It must be published only when the corresponding implementation and one-time legacy attribution migration are verified. This is not account-specific eligibility or an allowlist.

Required matching Rules and indexes:
- Fresh owner-only paired preparing receipt creation, even for unverified-email accounts, and read access to the deployment contract.
- Owner-scoped queries and exact absent reads for the enumerated paths in FirebaseSparkNativePreparation.kt, including actorUid collection-group indexes, the existing attributed legacy Expert ownership records, exact canonical orphan payloads, and bounded private quota paths. Owners may not read another user's private reports or backup contents.
- Exact owner-only delete permissions, including missing-parent-safe leaf operations, paired profile/handle and legacy media/catalog cleanup, exact V2 shared-feed unlink, and jobs/reviews/account-only quota/counter deletion. Existing ownership proofs may be deleted only by their verified owner and only after the associated media/feed entry is absent. Do not grant client writes to admin proof or shared quota namespaces.
- Ordinary client writes and privileged publication/queue writers must honor the permanent operation tombstone and not recreate owner data. Existing public readers must exclude a deleting owner and reject removed direct links and cache refreshes. A Firestore Rule does not constrain Admin SDK writers; verify their existing transaction fence too.
- Preserve minimal nonpublic operation/receipt tombstone as a late-write fence; it is not a public profile, content or cloud backup. Do not let the owner remove it while late writers can exist.

This commit does not change live Rules, create a deployment contract document, migrate live records, or deploy a new service. Historical data without trustworthy attribution must not be assigned to an owner by guesswork. Without migrated attribution and enforced writer fences the native operation remains pending rather than delete Auth early. These are Firebase-side integration requirements, not per-user provisioning.

## One final installed-app acceptance

Use the exact signed integrated #95 APK and disposable Preview accounts, including a fresh unverified account and one with actual owned publications, authored interactions, profile and backup. Do not manually seed readiness documents. Verify consent cancellation, the same pending receipt after a restart, successful reauthentication when necessary, all owned server paths and the Firebase Auth identity disappearing, guest catalog and direct-link absence, no resurrection by queued jobs, other users and shared assets unchanged, and already-downloaded local files untouched. Do not report acceptance until the live installed-app run confirms these facts.

## Legacy path

Older already-requested sealed operations use their original owner fence, inventory revision, and scope-specific proof contracts for recovery. This is not a prerequisite for the new native path.

Historical sealed-contract reference:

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
