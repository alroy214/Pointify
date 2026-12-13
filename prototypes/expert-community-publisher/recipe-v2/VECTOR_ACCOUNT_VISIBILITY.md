# Reversible Community account visibility — vector and profile slice

This source-only draft is not an available UI feature and does not change any
deployed rule, backend, production service, account, backup, secret or billing.
It complements Expert V2 attribution/visibility (#152) and the separate
permanent erasure operation. Do not enable any account visibility endpoint until
the deployment preconditions below are independently verified.

## What the transaction guarantees

- Server derives the UID from the authenticated, email-verified, project-bound
  Firebase principal. The only client inputs are desired state and expected
  revision. Nothing here accepts images, URLs, text, backups or other user data.
- Mobile code and #92 rules constrain vectors to ten owner-qualified document
  IDs. The trusted transactional owner query is bounded at eleven and must
  match the exact ten candidates it read; any historical noncanonical owner
  document blocks the whole operation. There is no partial success state.
- One Firestore transaction writes the two private account gates and transitions
  each published vector to its existing hidden status. The existing status-based
  public listing and sorting remain unchanged. A rule-side account lookup is not
  added to list; the catalogue cannot rely on rules as filters.
- The per-document hold records the revision only and is private because the
  row is hidden. Restore releases only matching held rows still marked hidden.
  Already hidden/moderated rows or drafts never become public from a toggle.
  Deleted/recreated rows do not gain a hold; owners and moderators must call a
  trusted suppress transition to permanently retire an account-held row.
  Any other trusted moderation code must clear the hold in the same write when
  explicitly suppressing it. No public metadata or rating is changed.
- Direct design, legacy icon, public-creator and handle reads are gated; owners
  retain previously allowed access. No unrestricted guest access is added to
  profile metadata. The handle stays reserved and foreign users cannot read the
  reservation. Client handle-name generation must distinguish an unavailable
  generated name from an unavailable service without exposing hidden owners.
- An erasing account or unknown/disagreeing marker fails closed. Erasure must
  establish its vector fence with the same bounded status-transition logic
  before claiming that public data is hidden; an erasing marker alone cannot
  filter the existing broad list query.
- The exact UID gate is Firestore Rules-readable internally only and not client
  readable/writable. The existing trusted Expert marker stays SHA-256 keyed.

## Boundaries and rollout gates

1. Source rules overlay is a review-only patch against the #92 source
   baseline, **not** a replacement for active Preview. Reconcile with active
   rules, self-star changes and #154 erasure fences; verify both match blocks
   remain trusted-only and no broader rule grants unintended access.
2. Audit historical vectors for exact owner ID/slot schema in Preview before
   rollout. The transaction rejects known noncanonical owned rows at runtime,
   not therefore proving all live legacy catalogs are attributable. Resolve any
   historical malformed or orphaned rows first. Confirm the owner index and
   Firestore serializable query/point-read behavior in a disposable demo emulator.
3. Deploy only with owner token authorization, the Rules-side publish fence,
   both exact-UID and hashed markers, and Expert provider owner attribution
   enforced. Verify reads and publication on all providers and which legacy
   mounts exist. Do not enable if old APKs/write paths or other intermediaries
   can bypass gating. Data already copied/offline cannot be recalled.
4. Connect a Preview-only authenticated endpoint to this primitive; surface
   current state and revision, not its marker location. Account UI must not
   claim success until it receives a committed response. Add coordinated tests
   for signed owner, verified other, guest, old APK and both Expert providers.

The portable fake-admin transaction suite covers hide/restore, ownership, loss
of a slot, explicit suppression, racing publication, stale retries, erasing,
unverified requests and fail-closed legacy rows. It is not a rules emulator or
live-endpoint test.
