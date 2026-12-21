# Pointify account privacy: Preview integration inventory

This source slice adds only the Expert V2 part of a future hide/unhide flow. **It is
not an account settings API and must not be sold as complete account hiding/deletion.**
There is no deployment, new IAM authority, effect on real users, or Firebase change.

## Public visibility

- Vector Community reads `designs` with `status == published` (category/rating/recency
  are also indexed). Creator pages add owner; public direct document and nested
  payload/reactions/report/star authorization still depends on published state.
  Firestore rules are not filters. A new lookup of per-account visibility in the
  existing public list rule must not be rolled out as a per-owner filter.
- Preserve vector visibility intent separately from effective status. Implement
  hide/unhide as a trusted job with ownership, a publish fence, and bounded
  transactional updates to effective status, remembering **only** previously
  published designs. Do not restore an individually hidden or moderation-held
  post. Return “hidden” only after all existing public rows and projections are
  swept, and keep new vector publish/restore blocked while hidden or erasing.
  Audit legacy direct document reads and public profile/handle reads too; enabling
  a new projection must be coordinated with older Preview app queries.
- Expert V2 reads `expertV2PublicMedia` through trusted HTTP only. Mutable
  `expertV2PublicFeed/recent` stores up to 20 IDs; it is not a complete owner
  index. Existing public media have no ownership field. Backfill via the
  trusted job's `publicationId` and hashed `owner`; verify the deterministic
  ID on every match, both directions, with bounded read-only migration inventory
  first. Do not infer owner from title, browser input or feed position. Quarantine
  unmatched rows as necessary before enforcement. The gateway writes immutable
  internal `ownerKey` for new confirmed publications and never exposes it.
- `communityAccountVisibility/{sha256(uid)}` is a trusted-only marker. Missing
  marker stays visible; only explicit `state: "visible"` is accepted as a
  visible existing marker. Hidden/erasing/unrecognized state denies read from
  direct media URL, omits feed item and blocks publishing within the original
  Firestore publication transaction. This does not block private review/backup.
  Later set `config/expertRecipeQueue.requireAttributedPublicMedia` only when
  migration is proven. Missing attribution becomes unavailable then, never
  guessed or served despite enforcement. Legacy Expert V1 and curated preset
  paths are separate and must each be audited for actual mounts/user attribution.
- Use a temporary or explicit migration state during hide and unhide and retain
  ordinary sign-in, verified-email checks, no uploads, backups and owner review.
  Other viewers cannot change the marker; no client allowance added. Internet
  recipients' already copied files cannot be recalled; existing gateway uses
  `Cache-Control: no-store`.

## Permanent erasure is a separate operation

- Require a valid ID token for the exact Preview project and recent provider
  reauthentication, plus explicit destructive confirmation. Derive UID from the
  verified token, never from a body field. Return a sanitized operation stage;
  never expose opaque hashes, credential, e-mail, or other user info. Keep
  a restricted idempotent operation with leases and paged cursors until verified.
- Before deleting, set erasing fence transactionally. Deny recreating public
  content/profile or private backup with an in-flight or stale token, and prevent
  trusted workers, web retries, quota handlers, and old APKs from rebuilding state.
  If rolling deployments aren't yet on the same contract, pause activation.
- Inventory and delete owned paths, using exact schema/index verification:
  `profiles/{uid}` and `blocks` subcollection; reciprocal `handles` ownership;
  owned `designs` and payload, stars, reactions, legacy comments and report
  subcollections as appropriate; actor’s ratings and reactions on other designs
  (remove stars and correct count atomically); `pointifyPrivateBackups/{uid}`;
  all ten `expertRecipeRequests/{uid}/slots` entries; Expert V2 trusted jobs,
  reviews, media, count, recent-feed entries and targeted daily account quota;
  independently inventory V1 published/claim rows and user-specific curated
  grants, if configured. Do not delete other accounts' backup, authored designs,
  global renderer assets or shared quota history. Security/audit/report retention,
  shared-statistics retention and aggregation must be decided explicitly rather
  than deleting records of unrelated reporters or silently promising erasure.
- Firestore does not recursively delete subcollections. Verify absence (and
  count correction) with the same owned queries, including known historical
  schemas. Consult index inventory before wide scans; use bounded trusted paging.
  Failure midway remains hidden and resumable; do not report completion while
  any associated user data persists. Pause safely on a bad/missing cursor.
- Delete Firebase Auth record **last**, with trusted server credentials for
  Preview only, then verify not found. The current gateway's Google identity /
  Firestore service-account contract is not evidence of Firebase Auth Admin
  deletion rights. No new scope or billing is approved by this source slice.
  A minimally identifying short-lived job tombstone may be needed to check
  final completion after Auth is gone; define retention before shipping.
  Never touch the user's local saved designs/files or delete a user's Google
  account. Keep fake-user emulator tests separate from any live project.
